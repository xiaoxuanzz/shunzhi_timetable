package cn.edu.sdpt.kebiao.core;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import cn.edu.sdpt.kebiao.net.ApiClient;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 课表数据仓库：内存缓存 + 加密磁盘缓存 + 网络拉取。
 *
 * 为什么要磁盘缓存：
 *   1. 断网/学校服务器挂了，照样能看课表、照样能收提醒；
 *   2. 提醒调度需要"未来若干天的课"，不能每次都联网；
 *   3. 切周次要"丝滑"，先出缓存再后台校准，避免白屏。
 *
 * 磁盘缓存里的课表 JSON **不含 token**（接口返回体里没有 token），
 * 但为避免"课表=个人隐私"被直接读到，仍然整体 AES-GCM 加密后落盘。
 */
public final class Repo {

    private static final String TAG = "Repo";
    private static final String CACHE_DIR = "kbcache";

    private final Context ctx;
    private final ApiClient api;
    private final TokenStore store;

    /**
     * (termId|week|a|s) → Schedule；超出上限丢最老的，避免长时间跑内存涨。
     *
     * <p>上限从 12 提到 40：每个周次会存两份（a=自动定位、s=指定周次），
     * 再加相邻两周的预取，12 条只够三四次翻页就把翻回去的周挤掉了 ——
     * 一挤掉就退化成"拿上一周的课凑数"，正是"翻周要重新刷新"的观感来源。
     */
    private final Map<String, Schedule> mem = Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, Schedule>(24, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Schedule> e) {
                    return size() > 40;
                }
            });

    /** 正在后台预取的周次，防止同一周被反复触发 */
    private final java.util.Set<Integer> prefetching =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Integer>());

    private volatile List<JSONObject> terms;
    private volatile String currentTermId;
    private volatile Integer detectedWeek;

    /** 某个 (term|week) 最近一次联网失败的时刻，用于退避 */
    private final Map<String, Long> failureAt =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    /** 失败后这么久之内先用兜底数据，不反复撞超时 */
    private static final long RETRY_BACKOFF_MS = 5 * 60 * 1000L;

    public Repo(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.api = new ApiClient(this.ctx);
        this.store = api.store();
    }

    public static Repo get(Context ctx) {
        return Holder.forContext(ctx);
    }

    private static final class Holder {
        private static volatile Repo INSTANCE;
        static Repo forContext(Context ctx) {
            Repo r = INSTANCE;
            if (r == null) {
                synchronized (Holder.class) {
                    if (INSTANCE == null) INSTANCE = new Repo(ctx);
                    r = INSTANCE;
                }
            }
            return r;
        }
    }

    public ApiClient api() { return api; }
    public TokenStore store() { return store; }

    // ------------------------------------------------------------ 学期

    public List<JSONObject> terms() throws CampusException {
        List<JSONObject> t = terms;
        if (t != null) return t;
        t = api.fetchTerms(false);
        terms = t;
        if (currentTermId == null) {
            for (JSONObject o : t) {
                if (o.optBoolean("current")) { currentTermId = o.optString("id"); break; }
            }
            if (currentTermId == null && !t.isEmpty()) currentTermId = t.get(0).optString("id");
            if (currentTermId != null) store.setTermId(currentTermId);
        }
        return t;
    }

    /**
     * 当前学期 id。
     * 只读内存与已持久化的值，**不联网** —— 联网补全由 {@link #terms()}
     * 在后台线程负责（登录成功、下拉刷新时都会调用）。
     */
    public String currentTermId() {
        if (currentTermId != null) return currentTermId;
        String saved = store.termId();
        if (saved != null) currentTermId = saved;
        return currentTermId;
    }

    public void setTermId(String id) {
        currentTermId = id;
        store.setTermId(id);
        detectedWeek = null;
    }

    // ------------------------------------------------------------ 课表

    /**
     * 取某一周课表。
     *
     * @param week 具体周次；传 -1 表示"自动定位本周"
     * @param force true = 绕过 5 分钟缓存强制重取
     *
     * 关键约定：**任何网络/鉴权失败都先回退到本地缓存**。
     * 因为上课提醒依赖这份数据排程 —— 如果 token 一过期就抛异常，
     * 提醒会跟着停摆，这是最不能接受的。回退后把失败原因记在
     * {@link #lastLoadError()}，由 UI 决定要不要引导重新登录。
     */
    public Schedule schedule(int week, boolean force) throws CampusException {
        String term = currentTermId();
        if (term == null) terms();
        term = currentTermId();

        boolean auto = week < 0;
        int reqWeek = auto ? 1 : week;
        String key = term + "|" + reqWeek + "|" + (auto ? "a" : "s");

        Schedule cached = mem.get(key);
        long nowMs = System.currentTimeMillis();
        boolean fresh = cached != null && !cached.stale
                && nowMs - cached.fetchedAt < Config.SCHEDULE_CACHE_MS;
        // 刚失败过就先用兜底数据，别每次都撞 20 秒超时（提醒排程会连续调用）
        Long lastFail = failureAt.get(key);
        boolean inBackoff = cached != null && cached.stale && lastFail != null
                && nowMs - lastFail < RETRY_BACKOFF_MS;
        if (!force && (fresh || inBackoff)) {
            if (auto) applyWeekFrom(cached);
            return cached;
        }

        CampusException failure = null;
        try {
            // ★ 自动定位的"零网络"快路径，必须在 fetchPeriodMode 之前判。
            //   以前 auto 模式的缓存 key 是 term|1|a，而真实数据存在 term|week|s 下，
            //   所以上面那段 fresh 判定对 auto 永远不成立，一进函数就先撞一次
            //   /Get_sjkbms 网络请求 —— 首页加载慢的一大半来自这里（哪怕刚拉过）。
            int targetWeek = reqWeek;
            if (auto) {
                Integer known = detectedWeek;
                if (known == null) known = prefsLastWeek(term);
                if (known != null && known >= 1 && known <= 40) {
                    targetWeek = known;
                    Schedule hit = mem.get(term + "|" + known + "|s");
                    if (hit == null) hit = mem.get(key);
                    boolean hitFresh = hit != null && !hit.stale
                            && nowMs - hit.fetchedAt < Config.SCHEDULE_CACHE_MS;
                    if (!force && hitFresh) {
                        // 内存里就是新鲜的：直接返回，一个网络请求都不发
                        applyWeekFrom(hit);
                        mem.put(key, hit);
                        return hit;
                    }
                }
            }
            String mode = api.fetchPeriodMode(false);
            String raw = api.fetchRawCurriculum(term, mode, targetWeek);
            Schedule sc = ScheduleParser.normalize(raw, targetWeek, term);
            String rawForSc = raw;          // 与 sc 内容同源的那份原始 JSON

            if (auto) {
                // ★ 优先用 (week, 真实周一) 反推 —— 自纠正，缓存里那份哪怕标签是
                //   第 12 周，也能算出真周次 8；currentWeek 只在缺真实周一时兜底。
                Integer serverWeek = sc.weekOfToday();
                if (serverWeek == null) serverWeek = sc.currentWeek;
                if (serverWeek == null) serverWeek = detectedWeek != null ? detectedWeek : targetWeek;
                detectedWeek = serverWeek;
                // 服务端探出的周次与缓存假设不一致：再拉真实周补一次（少见路径）
                if (serverWeek != null && serverWeek != targetWeek
                        && serverWeek >= 1 && serverWeek <= 40) {
                    int w = serverWeek;
                    String raw2 = api.fetchRawCurriculum(term, mode, w);
                    sc = ScheduleParser.normalize(raw2, w, term);
                    sc.currentWeek = w;
                    rawForSc = raw2;
                    sc.fetchedAt = System.currentTimeMillis();
                    mem.put(term + "|" + w + "|s", sc);
                }
            }
            sc.fetchedAt = System.currentTimeMillis();
            if (auto) {
                Integer real = sc.weekOfToday();
                detectedWeek = real != null ? real : sc.currentWeek;
            }
            // ⚠ 落盘必须存"sc 内容真正对应的那一周"。
            // 以前这里无条件存 targetWeek：自动定位时 targetWeek 是探路的第 1 周，
            // 于是磁盘上"最新"的文件永远是第 1 周 —— prefsLastWeek 按 mtime 找最近一周，
            // 下次进程冷启动又拿第 1 周当已知本周，首页在联网完成前兜底显示的也是第 1 周
            // （10-18 周日显示"第 1 周 · 周日"，就是这个）。
            saveDisk(term, sc.week, rawForSc);
            mem.put(key, sc);
            // ★ 永远按「这份数据真正是哪一周」再存一份。
            //   以前只在 sc.week == targetWeek 时才存：一旦服务端把请求周纠正成
            //   别的周（auto 探路、开学前/期末后），这份完整数据就只挂在
            //   targetWeek 那个 key 下，翻到 sc.week 时 memSchedule 直接 miss，
            //   只能拿"上一周里恰好也排在这周"的几门课凑数，等网络回来才补齐
            //   —— 用户报的「翻下一周有几门课要重新刷新」就是这条。
            mem.put(term + "|" + sc.week + "|s", sc);
            lastLoadError = null;
            failureAt.remove(key);
            return sc;
        } catch (CampusException e) {
            failure = e;
            lastLoadError = e;
            failureAt.put(key, nowMs);
            Logx.w(Logx.CAT_DATA, "联网取课表失败，改用本地缓存兜底：" + e.getMessage());
        } catch (Exception e) {
            failure = new CampusException("网络错误：" + e.getMessage());
            lastLoadError = failure;
            failureAt.put(key, nowMs);
            Logx.e(Logx.CAT_DATA, "联网取课表异常，改用本地缓存兜底", e);
        }

        // ---- 兜底：内存 → 磁盘（含自动定位时按"上周/本周"试探）----
        Schedule fallback = cached != null ? cached : loadDiskFallback(term, reqWeek, auto);
        if (fallback != null) {
            fallback.stale = true;
            mem.put(key, fallback);
            if (auto) applyWeekFrom(fallback);
            return fallback;
        }
        throw failure;
    }

    private volatile CampusException lastLoadError;

    /** 最近一次联网失败的原因；成功时为 null。UI 据此决定是否引导重新登录。 */
    public CampusException lastLoadError() { return lastLoadError; }

    /** 自动定位时网络失败，磁盘上可能存的是真实周次那一周，挨个找一份能用的 */
    private Schedule loadDiskFallback(String term, int reqWeek, boolean auto) {
        Schedule s = loadDisk(term, reqWeek);
        if (s != null) return s;
        if (!auto) return null;
        // 自动模式下磁盘里最可能命中的是"上一次成功的那一周"
        Integer last = prefsLastWeek(term);
        if (last != null) {
            Schedule byLast = loadDisk(term, last);
            if (byLast != null) {
                // ⚠ 别再把文件名里的周次写成 currentWeek。
                //   文件名 = 那份数据是"按哪一周拉的"，不是"今天是第几周"；
                //   以前这里 `byLast.currentWeek = last`，于是磁盘上那份第 12 周
                //   的缓存被硬标成"本周 12"，用户看到的「第 8 周显示成第 12 周」
                //   有一半来自这里。currentWeek 交给日期表反算，算不出就置 null。
                byLast.currentWeek = byLast.weekOfToday();
                return byLast;
            }
        }
        return newestCachedSchedule(term);
    }

    private Integer prefsLastWeek(String term) {
        try {
            File dir = new File(ctx.getFilesDir(), CACHE_DIR);
            File[] fs = dir.exists() ? dir.listFiles() : null;
            if (fs == null) return null;
            int best = -1;
            long bestMtime = 0;
            for (File f : fs) {
                String n = f.getName();
                if (!n.startsWith(term + "_")) continue;
                int w = Integer.parseInt(n.substring(term.length() + 1, n.length() - 4));
                if (f.lastModified() >= bestMtime) { bestMtime = f.lastModified(); best = w; }
            }
            return best > 0 ? best : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 随便找一份该学期的缓存课表，用于"完全没网也要能提醒" */
    private Schedule newestCachedSchedule(String term) {
        try {
            File dir = new File(ctx.getFilesDir(), CACHE_DIR);
            File[] fs = dir.exists() ? dir.listFiles() : null;
            if (fs == null) return null;
            File best = null;
            for (File f : fs) {
                if (!f.getName().startsWith(term + "_")) continue;
                if (best == null || f.lastModified() > best.lastModified()) best = f;
            }
            if (best == null) return null;
            int w = Integer.parseInt(best.getName()
                    .substring(term.length() + 1, best.getName().length() - 4));
            Schedule s = loadDisk(term, w);
            if (s != null) s.currentWeek = s.weekOfToday();
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 只读**内存**里某一周已经拉过的课表，返回 null 表示这周还没拉过。
     *
     * <p>翻周次时先用它：翻回看过的周次能立刻拿到完整数据（而不是拿"当前这一周
     * 里恰好也排在那周"的几门课凑数），一帧完成、零网络、零磁盘。
     * 不碰磁盘是刻意的 —— 磁盘解密要过 Keystore，放在翻页路径上就是掉帧。
     */
    public Schedule memSchedule(int week) {
        String term = currentTermId();
        if (term == null || week < 1) return null;
        Schedule s = mem.get(term + "|" + week + "|s");
        if (s == null) s = mem.get(term + "|" + week + "|a");
        return s;
    }

    /**
     * 后台把某一周预取进内存，供 {@link #memSchedule(int)} 命中。
     *
     * <p>学校接口 {@code /njwhd/student/curriculum} 是**按 week 参数只返回那一周**的，
     * 内存里从来没有整学期。所以翻到没拉过的周时，只能先拿"当前这份数据按新周次过滤"
     * 凑出几个块，等网络回来再补齐 —— 表现就是「翻下一周有几门课不显示，得下拉刷新」。
     *
     * <p>治法不是等用户翻页时再发请求，而是**提前把左右相邻两周拉好**：
     * 用户在读第 8 周的时候，第 7/9 周已经在后台落到内存里，翻页时直接命中，
     * 一帧画完、零等待、零残缺。
     *
     * <p>失败静默吞掉 —— 预取只是加速，翻到那一周时 {@link #schedule} 还有正常路径兜底。
     */
    public void prefetch(final int week) {
        if (week < 1 || week > 40) return;
        final String term = currentTermId();
        if (term == null) return;
        if (memSchedule(week) != null) return;
        if (!prefetching.add(week)) return;
        Thread t = new Thread(() -> {
            try {
                String mode = api.fetchPeriodMode(false);
                String raw = api.fetchRawCurriculum(term, mode, week);
                Schedule sc = ScheduleParser.normalize(raw, week, term);
                sc.fetchedAt = System.currentTimeMillis();
                mem.put(term + "|" + week + "|s", sc);
                Logx.i(Logx.CAT_DATA, "预取第 " + week + " 周完成：" + sc.courses.size() + " 条");
            } catch (Exception e) {
                Logx.w(Logx.CAT_DATA, "预取第 " + week + " 周失败（忽略）：" + e.getMessage());
            } finally {
                prefetching.remove(week);
            }
        }, "kb-prefetch-week");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 从一份课表里算出"今天是第几周"，并写进 detectedWeek。
     *
     * <p>优先级：
     * <ol>
     *   <li>{@link Schedule#weekOfToday()} —— 由 (week, 接口给的真实周一) 反推，
     *       **自纠正**：缓存里存的哪怕是第 12 周那份，拿它和今天的周一一减就能
     *       还原成真周次 8；</li>
     *   <li>{@code sc.currentWeek} —— 接口日期表反算的值，正常情况下等价于上一条，
     *       只在没有真实周一时兜底。</li>
     * </ol>
     *
     * <p>为什么不能只信 currentWeek：它一旦被写坏（delta&lt;0 时回显请求周），
     * 就会成为下一次自动定位的输入，拉回来的又是那一周的数据，
     * 反算继续失败 —— 从此永久锁在那个错误周次上。
     */
    private void applyWeekFrom(Schedule sc) {
        if (sc == null) return;
        Integer w = sc.weekOfToday();
        if (w == null) w = sc.currentWeek;
        if (w != null && w >= 1) detectedWeek = w;
    }

    /**
     * 只读内存里的本周周次，**绝不碰磁盘**。
     *
     * <p>给渲染路径用：{@link #detectedWeek()} 在内存没有时会去
     * {@code peekSchedule} → 磁盘解密 + 整份 JSON 解析，那是几毫秒到几十毫秒的
     * Keystore 调用。它以前被 {@code ScheduleActivity.todayDowIfCurrentWeek()}
     * 每帧调一次（画网格、建星期栏、切视图都走），冷启动那一刻正好是 null，
     * 于是首屏就在主线程上解了一次盘 —— 这就是"进课表先顿一下"。
     *
     * <p>拿不到就返回 null，调用方按"不是本周"处理即可，等后台 warmUp 填好值
     * 之后自然会重画一次。
     */
    public Integer detectedWeekFast() {
        return detectedWeek;
    }

    /**
     * 本周是第几周。只读缓存，**不联网**，主线程可安全调用。
     *
     * <p>每次都会用缓存里那份课表的真实周一对今天做一次校正 ——
     * 以前这里是"有值就直接返回"，于是任何一次写错的周次都会被永久留在内存里
     * （用户看到的「现在第 8 周，进去显示第 12 周」就是它）。
     */
    public Integer detectedWeek() {
        Schedule sc = peekSchedule(-1);
        if (sc != null) applyWeekFrom(sc);
        return detectedWeek;
    }

    /**
     * 只读缓存（内存 → 磁盘），**绝不联网**。
     *
     * 提醒排程必须走这条路：它可能在主线程被调用（登录成功后立刻排程），
     * 而且"断网也要能提醒"本来就是需求。缓存的更新交给
     * {@link #schedule} / SyncWorker / 下拉刷新负责。
     *
     * @return 找不到任何缓存时返回 null
     */
    public Schedule peekSchedule(int week) {
        String term = currentTermId();
        if (term == null) return null;
        boolean auto = week < 0;
        int reqWeek = auto ? (detectedWeek != null ? detectedWeek : 1) : week;
        String key = term + "|" + reqWeek + "|" + (auto ? "a" : "s");

        Schedule inMem = mem.get(key);
        if (inMem != null) {
            if (auto) applyWeekFrom(inMem);
            return inMem;
        }
        Schedule disk = loadDiskFallback(term, reqWeek, auto);
        if (disk != null) {
            disk.stale = true;
            mem.put(key, disk);
            if (auto) applyWeekFrom(disk);
            return disk;
        }
        return null;
    }

    /** 强制刷新当前学期课表（供"重新拉取"和后台任务用） */
    public Schedule refresh(boolean force) throws CampusException {
        return schedule(-1, force);
    }

    // ------------------------------------------------------------ 磁盘缓存

    private File cacheFile(String term, int week) {
        File dir = new File(ctx.getFilesDir(), CACHE_DIR);
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, term + "_" + week + ".bin");
    }

    /**
     * 课表落盘：整份 JSON 用同一把 Keystore 密钥加密。
     *
     * 每次写入都由 Crypto 生成**新的随机 IV** 并随密文一起存。
     * 不能拿 (学期,周次) 派生固定 IV —— 同一周次重复保存会重用 GCM nonce，
     * 那是会直接泄露明文异或、并可被伪造的严重错误。
     */
    private void saveDisk(String term, int week, String rawJson) {
        File f = cacheFile(term, week);
        try {
            byte[] iv, ct;
            synchronized (diskLock) {
                byte[][] out = Crypto.encrypt(ctx, diskTag(term, week),
                        rawJson.getBytes(StandardCharsets.UTF_8));
                iv = out[0];
                ct = out[1];
            }
            java.io.DataOutputStream os = new java.io.DataOutputStream(
                    new java.io.FileOutputStream(f + ".tmp"));
            try {
                os.writeShort(iv.length);
                os.write(iv);
                os.writeInt(ct.length);
                os.write(ct);
            } finally {
                os.close();
            }
            File target = new File(f.getPath());
            if (target.exists()) target.delete();
            if (!new File(f + ".tmp").renameTo(target)) {
                f.delete();
                Logx.w(Logx.CAT_DATA, "课表缓存改名失败，已放弃落盘");
            }
        } catch (Exception e) {
            // 缓存写不进去不影响使用，下次联网重新拉
            Logx.w(Logx.CAT_DATA, "课表落盘失败（不影响使用）：" + e.getMessage());
            f.delete();
        }
    }

    private final Object diskLock = new Object();

    private static String diskTag(String term, int week) {
        return "sched|" + term + "|" + week;
    }

    private Schedule loadDisk(String term, int week) {
        File f = cacheFile(term, week);
        if (!f.exists()) return null;
        try {
            byte[] iv, ct;
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f));
            try {
                int ivLen = in.readUnsignedShort();
                if (ivLen <= 0 || ivLen > 32) return null;
                iv = new byte[ivLen];
                in.readFully(iv);
                int len = in.readInt();
                if (len <= 0 || len > 8 * 1024 * 1024) return null;
                ct = new byte[len];
                in.readFully(ct);
            } finally {
                in.close();
            }
            String raw;
            synchronized (diskLock) {
                raw = new String(Crypto.decrypt(ctx, diskTag(term, week), iv, ct),
                        StandardCharsets.UTF_8);
            }
            Schedule sc = ScheduleParser.normalize(raw, week, term);
            sc.fetchedAt = f.lastModified();
            sc.stale = true;      // 磁盘读出来的一律先标旧，由调用方决定是否刷新
            return sc;
        } catch (Exception e) {
            // 换设备 / 换签名 / 文件被改过都会走到这里：删掉重来，不崩
            Logx.w(Logx.CAT_DATA, "课表缓存不可用，已丢弃：" + e.getMessage());
            f.delete();
            return null;
        }
    }

    // ------------------------------------------------------------ 未来课程

    /**
     * 算出 [今天, +days] 范围内每一节课的"发生"，含准确的开始时刻。
     *
     * 提醒调度完全依赖这个，所以它**只读缓存、绝不联网**：
     * 既保证"断网也能提醒"，也保证在主线程调用不会触发
     * NetworkOnMainThreadException（登录成功后会立刻排程）。
     *
     * 日期换算用接口给的"本周周一"做基准：
     *   日期 = 基准周一 + 7×(目标周次 − 基准周次) + (星期 − 1)
     * 这样跨月、跨年、寒假都不会靠猜月份。
     */
    public List<Occurrence> upcomingOccurrences(int days) {
        List<Occurrence> out = new ArrayList<>();
        try {
            String term = currentTermId();
            if (term == null) return out;
            Schedule sc = peekSchedule(-1);
            if (sc == null) sc = peekSchedule(1);
            if (sc == null) {
                Logx.i(Logx.CAT_ALARM, "本机还没有课表缓存，无法排提醒");
                return out;
            }
            java.time.LocalDate baseMonday = sc.weekMonday;
            int baseWeek = sc.week;
            if (baseMonday == null) {
                baseMonday = java.time.LocalDate.now().with(java.time.DayOfWeek.MONDAY);
            }

            java.time.LocalDate today = java.time.LocalDate.now();
            for (int offset = 0; offset < days; offset++) {
                java.time.LocalDate date = today.plusDays(offset);
                int dow = date.getDayOfWeek().getValue();
                // 该日期落在第几周：相对基准周一的周数差
                long weeksFromBase = java.time.temporal.ChronoUnit.DAYS.between(
                        baseMonday.with(java.time.DayOfWeek.MONDAY),
                        date.with(java.time.DayOfWeek.MONDAY)) / 7;
                int week = (int) (baseWeek + weeksFromBase);
                if (week < 1 || week > sc.totalWeeks) continue;

                for (Course c : sc.coursesFor(dow, week)) {
                    Occurrence o = new Occurrence();
                    o.date = date.toString();
                    o.day = dow;
                    o.week = week;
                    o.courseName = c.name;
                    o.room = c.room;
                    o.teacher = c.teacher;
                    o.startSection = c.startSection;
                    o.endSection = c.endSection;
                    o.startMinutes = toMinutes(c.startTime);
                    o.endMinutes = toMinutes(c.endTime);
                    if (o.endMinutes <= o.startMinutes) o.endMinutes = o.startMinutes + 90;
                    o.areaCode = Campus.areaCodeOf(c.room);
                    o.key = o.date + "|" + c.key();
                    out.add(o);
                }
            }
            out.sort((a, b) -> Long.compare(a.startEpochMs(), b.startEpochMs()));
        } catch (Exception e) {
            Log.w(TAG, "计算未来课程失败", e);
        }
        return out;
    }

    private static int toMinutes(String hhmm) {
        if (hhmm == null) return 0;
        String[] p = hhmm.split(":");
        try {
            return Integer.parseInt(p[0].trim()) * 60 + Integer.parseInt(p[1].trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 清掉所有缓存与凭据（退出登录时调用）。
     *
     * 连 Keystore 密钥一起销毁：这样即便有人事后从数据分区
     * 或一份旧备份里翻出残留密文，也已经无从解密。
     */
    public void clearAll() {
        mem.clear();
        terms = null;
        currentTermId = null;
        detectedWeek = null;
        lastLoadError = null;
        failureAt.clear();
        File dir = new File(ctx.getFilesDir(), CACHE_DIR);
        if (dir.exists()) {
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
        }
        store.clear();
        store.clearSavedPassword();   // 退出登录 = 连"记住的密码"一起清掉
        Crypto.destroyKey();
    }

    /**
     * 只清缓存，不动登录状态 —— 供设置页「清除缓存」用。
     *
     * <p>清的范围：内存里的课表 LRU + 学期/周次探测结果、files/kbcache 下的加密课表、
     * cache/notice（公告附件）、cache/update（下载好的安装包）、cache/export（导出日志的临时文件）。
     * <b>不清</b> TokenStore / Keystore 密钥 —— 清完缓存仍然是登录态，下拉一次就重新拉回来。
     *
     * @return 释放掉的字节数（给用户一个"确实清掉了东西"的反馈）
     */
    public long clearCache() {
        mem.clear();
        prefetching.clear();
        terms = null;
        currentTermId = null;
        detectedWeek = null;
        lastLoadError = null;
        failureAt.clear();

        long freed = 0L;
        freed += wipe(new File(ctx.getFilesDir(), CACHE_DIR));   // 加密课表
        freed += wipe(new File(ctx.getCacheDir(), "notice"));    // 公告附件
        freed += wipe(new File(ctx.getCacheDir(), "update"));    // 已下载的安装包
        freed += wipe(new File(ctx.getCacheDir(), "export"));    // 导出的日志临时文件
        Logx.i(Logx.CAT_DATA, "清除缓存：释放 " + freed + " 字节");
        return freed;
    }

    /** 递归删目录内容（保留目录本身），返回释放字节数。 */
    private static long wipe(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) {
            long len = f.length();
            return f.delete() ? len : 0L;
        }
        long sum = 0L;
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) sum += wipe(c);
        return sum;
    }

    /** 当前缓存占用字节数（内存不计，只算磁盘），设置页用来显示「已用 x」。 */
    public long cacheBytes() {
        long sum = 0L;
        sum += sizeOf(new File(ctx.getFilesDir(), CACHE_DIR));
        sum += sizeOf(new File(ctx.getCacheDir(), "notice"));
        sum += sizeOf(new File(ctx.getCacheDir(), "update"));
        sum += sizeOf(new File(ctx.getCacheDir(), "export"));
        return sum;
    }

    private static long sizeOf(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        long sum = 0L;
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) sum += sizeOf(c);
        return sum;
    }
}
