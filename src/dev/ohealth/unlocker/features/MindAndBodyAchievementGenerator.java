package dev.ohealth.unlocker.features;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import dev.ohealth.unlocker.Xp;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Synthesizes and persists Mind and Body Achievements (DBPhysicalMentalAchievement, table 1075)
 * from real OnePlus Watch 2R database tables (1002 SportDataStat, 1074 PhysicalMentalStat,
 * 1073 PhysicalMentalStatus, 1052 SleepDayStat, 1011 SleepDataStat, 1081 SunshineStat).
 */
public final class MindAndBodyAchievementGenerator {

    private static final String TAG = "OHealthUnlocker";
    private static final long QUERY_TIMEOUT_SEC = 12L;
    private static final long MIN_SYNC_INTERVAL_MS = 15_000L;
    private static final int DAYS_BACKFILL = 30;

    private static final AtomicBoolean sRunning = new AtomicBoolean(false);
    private static volatile long sLastSyncMs = 0L;

    private MindAndBodyAchievementGenerator() {
    }

    public static void syncAsync(boolean force) {
        syncAsync(force, null, 0L, 0L, null);
    }

    public static void syncAsync(final boolean force,
                                 final WeakReference<Object> stressVmRef,
                                 final long vmStartMs,
                                 final long vmEndMs,
                                 final WeakReference<Activity> achHistoryActRef) {
        long now = System.currentTimeMillis();
        if (!force && (now - sLastSyncMs < MIN_SYNC_INTERVAL_MS)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                syncInternal(force, stressVmRef, vmStartMs, vmEndMs, achHistoryActRef);
            }
        }, "OHealthUnlocker-AchSync");
        t.setDaemon(true);
        t.start();
    }

    private static void syncInternal(boolean force,
                                     WeakReference<Object> stressVmRef,
                                     long vmStartMs,
                                     long vmEndMs,
                                     WeakReference<Activity> achHistoryActRef) {
        long now = System.currentTimeMillis();
        if (!force && (now - sLastSyncMs < MIN_SYNC_INTERVAL_MS)) {
            return;
        }
        if (!sRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            String ssoid = resolveSsoid();
            if (ssoid == null || ssoid.isEmpty()) {
                Xp.log(TAG, "MindAndBodyAchievementGenerator: empty ssoid, skipping");
                return;
            }
            String[] dev = resolveDevice();
            String dataClient = dev[0];
            String clientModel = dev[1];
            if (dataClient == null || dataClient.isEmpty()) {
                dataClient = clientModel;
            }

            LocalDate today = LocalDate.now();
            int todayInt = toDateInt(today);
            long startMs = today.minusDays(DAYS_BACKFILL - 1).atStartOfDay(ZoneId.systemDefault())
                    .toInstant().toEpochMilli();

            // 1. SportDataStat (table 1002): steps, calories, workout minutes, move-about sessions + goals
            Map<Integer, SportDay> sportMap = new HashMap<>();
            List<?> sportRows = readSportDataStats(ssoid, startMs, now);
            for (Object row : sportRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                if (dateInt <= 0) {
                    continue;
                }
                SportDay sd = sportMap.get(dateInt);
                if (sd == null) {
                    sd = new SportDay();
                    sportMap.put(dateInt, sd);
                }
                sd.step = Math.max(sd.step, toInt(Xp.callMethod(row, "getTotalSteps")));
                sd.stepGoal = Math.max(sd.stepGoal, toInt(Xp.callMethod(row, "getCurrentDayStepsGoal")));
                sd.activityCount = Math.max(sd.activityCount, toInt(Xp.callMethod(row, "getTotalMoveAboutTimes")));
                sd.activityCountGoal = Math.max(sd.activityCountGoal, toInt(Xp.callMethod(row, "getCurrentDayMoveAboutTimesGoal")));
                sd.exercise = Math.max(sd.exercise, toInt(Xp.callMethod(row, "getTotalWorkoutMinutes")));
                sd.exerciseGoal = Math.max(sd.exerciseGoal, toInt(Xp.callMethod(row, "getCurrentDayWorkoutGoal")));
                sd.calorie = Math.max(sd.calorie, (int) toLong(Xp.callMethod(row, "getTotalCalories")));
                sd.calorieGoal = Math.max(sd.calorieGoal, toInt(Xp.callMethod(row, "getCurrentDayCaloriesGoal")));
            }

            // 2. PhysicalMentalStat (table 1074) + PhysicalMentalStatus (table 1073) fallback
            Map<Integer, int[]> pmMap = new HashMap<>();
            List<?> pmStatRows = readTable(ssoid, 1074, startMs, now, 60, 0, 4, 0, -1);
            for (Object row : pmStatRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                int avg = toInt(Xp.callMethod(row, "getAvgStress"));
                int state = toInt(Xp.callMethod(row, "getStressState"));
                if (dateInt > 0 && avg > 0) {
                    pmMap.put(dateInt, new int[]{avg, state > 0 ? state : wellnessToState(avg)});
                }
            }
            long pmStatusStart = today.minusDays(6).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
            List<?> pmStatusRows = readTable(ssoid, 1073, pmStatusStart, now, 0, 0, 0, 0, -1);
            Map<Integer, long[]> pmAcc = new HashMap<>();
            ZoneId zone = ZoneId.systemDefault();
            for (Object row : pmStatusRows) {
                long ts = toLong(Xp.callMethod(row, "getDataCreatedTimestamp"));
                int w = toInt(Xp.callMethod(row, "getStress"));
                if (ts <= 0 || w <= 0 || w > 100) {
                    continue;
                }
                int dInt = toDateInt(Instant.ofEpochMilli(ts).atZone(zone).toLocalDate());
                long[] acc = pmAcc.get(dInt);
                if (acc == null) {
                    acc = new long[2];
                    pmAcc.put(dInt, acc);
                }
                acc[0] += w;
                acc[1] += 1;
            }
            for (Map.Entry<Integer, long[]> e : pmAcc.entrySet()) {
                if (!pmMap.containsKey(e.getKey()) && e.getValue()[1] > 0) {
                    int avg = (int) Math.round((double) e.getValue()[0] / e.getValue()[1]);
                    pmMap.put(e.getKey(), new int[]{avg, wellnessToState(avg)});
                }
            }

            // 3. Sleep duration & bedtime (table 1052 SleepDayStat & table 1011 SleepDataStat)
            Map<Integer, int[]> sleepMap = new HashMap<>();
            List<?> sleepDayRows = readTable(ssoid, 1052, startMs, now, 60, 0, 4, 0, -1);
            for (Object row : sleepDayRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                if (dateInt <= 0) {
                    continue;
                }
                int durMin = normalizeSleepMinutes(toLong(Xp.callMethod(row, "getTotalSleepTime")));
                int bedMin = timestampToMinuteOfDay(toLong(Xp.callMethod(row, "getSleepInTime")), zone);
                mergeSleepEntry(sleepMap, dateInt, durMin, bedMin);
            }
            List<?> sleepDataRows = readTable(ssoid, 1011, startMs, now, 60, 0, 4, 2, -1);
            for (Object row : sleepDataRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                if (dateInt <= 0) {
                    continue;
                }
                int durMin = normalizeSleepMinutes(toLong(Xp.callMethod(row, "getTotalSleepTime")));
                int bedMin = timestampToMinuteOfDay(toLong(Xp.callMethod(row, "getFallAsleep")), zone);
                mergeSleepEntry(sleepMap, dateInt, durMin, bedMin);
            }

            // 4. Sun exposure (table 1081 SunshineStat)
            Map<Integer, int[]> sunMap = new HashMap<>();
            List<?> sunRows = readTable(ssoid, 1081, startMs, now, 60, 0, 4, 0, -1);
            if (sunRows.isEmpty()) {
                sunRows = readTable(ssoid, 1081, startMs, now, 60, 0, 0, 0, -1);
            }
            for (Object row : sunRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                int dur = toInt(Xp.callMethod(row, "getTotalDuration"));
                int target = toInt(Xp.callMethod(row, "getTargetDuration"));
                if (dateInt > 0 && dur > 0) {
                    sunMap.put(dateInt, new int[]{dur, target > 0 ? target : 20});
                }
            }

            // 5. User preferences for goals & displayed target items
            String relaxPref = readUserPreference(ssoid, dataClient, "MEDITATION_BREATH_VALUE", "1");
            int relaxGoalSec = Math.max(1, parseIntOrDefault(relaxPref, 1)) * 60;
            String bedPref = readUserPreference(ssoid, dataClient, "NAP_REGULAREARLYBEDTIME", "1380");
            int bedGoalMin = parseIntOrDefault(bedPref, 1380);
            if (bedGoalMin <= 0) {
                bedGoalMin = 1380;
            }
            String sunPref = readUserPreference(ssoid, dataClient, "NAP_SUNSHINEDURATION", "20");
            int sunGoalMin = parseIntOrDefault(sunPref, 20);
            if (sunGoalMin <= 0) {
                sunGoalMin = 20;
            }
            String defaultTargets = sunMap.isEmpty() ? "1,3,4,7,8" : "1,3,4,7,9";
            String targetDisplay = readUserPreference(ssoid, dataClient, "NAP_NEWGOALSETTINGSELECTED", defaultTargets);
            if (targetDisplay == null || targetDisplay.trim().isEmpty()) {
                targetDisplay = defaultTargets;
            }
            Set<Integer> activeGoals = parseGoalSet(targetDisplay);
            if (activeGoals.isEmpty()) {
                targetDisplay = defaultTargets;
                activeGoals = parseGoalSet(targetDisplay);
            }

            // 6. Union dates and build PhysicalMentalAchievement list
            TreeSet<Integer> allDates = new TreeSet<>();
            allDates.addAll(sportMap.keySet());
            allDates.addAll(pmMap.keySet());
            allDates.addAll(sleepMap.keySet());
            allDates.addAll(sunMap.keySet());

            Class<?> achClass = Xp.findClass("com.heytap.databaseengine.model.physicalMental.PhysicalMentalAchievement");
            Constructor<?> achCtor = achClass.getDeclaredConstructor();
            achCtor.setAccessible(true);

            ArrayList<Object> records = new ArrayList<>();
            String todaySummary = "none";

            for (Integer dateObj : allDates) {
                int dateInt = dateObj.intValue();
                SportDay sd = sportMap.get(dateInt);
                int[] pm = pmMap.get(dateInt);
                int[] sl = sleepMap.get(dateInt);
                int[] sn = sunMap.get(dateInt);

                int pmAvg = pm != null ? pm[0] : 0;
                int statusLevel = pm != null ? pm[1] : 0;
                int step = sd != null ? sd.step : 0;
                int stepGoal = (sd != null && sd.stepGoal > 0) ? sd.stepGoal : 8000;
                int actCount = sd != null ? sd.activityCount : 0;
                int actGoal = (sd != null && sd.activityCountGoal > 0) ? sd.activityCountGoal : 12;
                int exercise = sd != null ? sd.exercise : 0;
                int exerciseGoal = (sd != null && sd.exerciseGoal > 0) ? sd.exerciseGoal : 30;
                int calorie = sd != null ? sd.calorie : 0;
                int calorieGoal = (sd != null && sd.calorieGoal > 0) ? sd.calorieGoal : 300000;
                int sleepDur = sl != null ? sl[0] : 0;
                int bedTime = sl != null ? sl[1] : 0;
                int sunshine = sn != null ? sn[0] : 0;
                int sunshineGoal = (sn != null && sn[1] > 0) ? sn[1] : sunGoalMin;
                int relaxDur = 0;

                if (pmAvg == 0 && step == 0 && actCount == 0 && sleepDur == 0
                        && bedTime == 0 && exercise == 0 && calorie == 0 && sunshine == 0) {
                    continue;
                }

                // 5 achievement slots matching z35.java rules
                int achievedCount = 0;
                int rawProgress = 0;

                // Slot 1: Mind & Body (1)
                if (pmAvg >= 50) {
                    achievedCount++;
                    rawProgress += 20;
                } else {
                    rawProgress += proportionalScore(pmAvg, 50);
                }

                // Slot 2: Regular Bedtime (2) or Sleep Duration (3)
                if (activeGoals.contains(2)) {
                    if (bedTime > 0 && bedTime <= bedGoalMin) {
                        achievedCount++;
                        rawProgress += 20;
                    } else if (bedTime > 0) {
                        rawProgress += 10;
                    }
                } else {
                    if (sleepDur >= 420) {
                        achievedCount++;
                        rawProgress += 20;
                    } else {
                        rawProgress += proportionalScore(sleepDur, 420);
                    }
                }

                // Slot 3: Exercise (5) or Calories (6) or Steps (4)
                if (activeGoals.contains(5)) {
                    if (exerciseGoal > 0 && exercise >= exerciseGoal) {
                        achievedCount++;
                        rawProgress += 20;
                    } else {
                        rawProgress += proportionalScore(exercise, exerciseGoal);
                    }
                } else if (activeGoals.contains(6)) {
                    if (calorieGoal > 0 && calorie >= calorieGoal) {
                        achievedCount++;
                        rawProgress += 20;
                    } else {
                        rawProgress += proportionalScore(calorie, calorieGoal);
                    }
                } else {
                    if (stepGoal > 0 && step >= stepGoal) {
                        achievedCount++;
                        rawProgress += 20;
                    } else {
                        rawProgress += proportionalScore(step, stepGoal);
                    }
                }

                // Slot 4: Activity Sessions (7)
                if (actGoal > 0 && actCount >= actGoal) {
                    achievedCount++;
                    rawProgress += 20;
                } else {
                    rawProgress += proportionalScore(actCount, actGoal);
                }

                // Slot 5: Sun Exposure (9) or Relax (8)
                if (activeGoals.contains(9)) {
                    if (sunshineGoal > 0 && sunshine >= sunshineGoal) {
                        achievedCount++;
                        rawProgress += 20;
                    } else {
                        rawProgress += proportionalScore(sunshine, sunshineGoal);
                    }
                } else {
                    if (relaxGoalSec > 0 && relaxDur >= Math.max(relaxGoalSec, 2)) {
                        achievedCount++;
                        rawProgress += 20;
                    } else {
                        rawProgress += proportionalScore(relaxDur, Math.max(relaxGoalSec, 60));
                    }
                }

                int progress;
                int level;
                if (achievedCount >= 5) {
                    progress = 100;
                    level = 2; // PERFECT
                } else if (achievedCount == 4) {
                    progress = Math.max(80, Math.min(99, rawProgress));
                    level = 1; // GOOD
                } else {
                    progress = Math.max(1, Math.min(79, rawProgress));
                    level = 0; // NORMAL
                }

                Object ach = achCtor.newInstance();
                Xp.callMethod(ach, "setSsoid", ssoid);
                Xp.callMethod(ach, "setDate", Integer.valueOf(dateInt));
                Xp.callMethod(ach, "setDataClient", dataClient);
                Xp.callMethod(ach, "setClientModel", clientModel);
                Xp.callMethod(ach, "setLevel", Integer.valueOf(level));
                Xp.callMethod(ach, "setProgress", Integer.valueOf(progress));
                Xp.callMethod(ach, "setPhysicalMentalAvg", Integer.valueOf(pmAvg));
                Xp.callMethod(ach, "setStatusLevel", Integer.valueOf(statusLevel));
                Xp.callMethod(ach, "setVitalityAvg", Integer.valueOf(0));
                Xp.callMethod(ach, "setVitalityGoal", Integer.valueOf(0));
                Xp.callMethod(ach, "setStep", Integer.valueOf(step));
                Xp.callMethod(ach, "setStepGoal", Integer.valueOf(stepGoal));
                Xp.callMethod(ach, "setActivityCount", Integer.valueOf(actCount));
                Xp.callMethod(ach, "setActivityCountGoal", Integer.valueOf(actGoal));
                Xp.callMethod(ach, "setSleepDuration", Integer.valueOf(sleepDur));
                Xp.callMethod(ach, "setSleepDurationGoalMin", Integer.valueOf(420));
                Xp.callMethod(ach, "setSleepDurationGoalMax", Integer.valueOf(540));
                Xp.callMethod(ach, "setRelaxDuration", Integer.valueOf(relaxDur));
                Xp.callMethod(ach, "setRelaxDurationGoal", Integer.valueOf(relaxGoalSec));
                Xp.callMethod(ach, "setDisplay", Integer.valueOf(1));
                Xp.callMethod(ach, "setSyncStatus", Integer.valueOf(0));
                Xp.callMethod(ach, "setStatsVersion", Integer.valueOf(1));
                Xp.callMethod(ach, "setShouldSkipToday", Integer.valueOf(0));
                Xp.callMethod(ach, "setTodaySkipReason", Integer.valueOf(0));
                Xp.callMethod(ach, "setSunshine", Integer.valueOf(sunshine));
                Xp.callMethod(ach, "setSunshineGoal", Integer.valueOf(sunshineGoal));
                Xp.callMethod(ach, "setRegularBedTime", Integer.valueOf(bedTime));
                Xp.callMethod(ach, "setRegularBedTimeGoal", Integer.valueOf(bedGoalMin));
                Xp.callMethod(ach, "setExercise", Integer.valueOf(exercise));
                Xp.callMethod(ach, "setExerciseGoal", Integer.valueOf(exerciseGoal));
                Xp.callMethod(ach, "setCalorie", Integer.valueOf(calorie));
                Xp.callMethod(ach, "setCalorieGoal", Integer.valueOf(calorieGoal));
                Xp.callMethod(ach, "setTargetItemDisplay", targetDisplay);
                records.add(ach);

                if (dateInt == todayInt) {
                    todaySummary = "date=" + dateInt + " prog=" + progress + "% lvl=" + level
                            + " pm=" + pmAvg + " step=" + step + "/" + stepGoal
                            + " sleep=" + sleepDur + "m act=" + actCount + "/" + actGoal
                            + " sun=" + sunshine + "/" + sunshineGoal + "m";
                }
            }

            sLastSyncMs = System.currentTimeMillis();
            if (records.isEmpty()) {
                Xp.log(TAG, "MindAndBodyAchievementGenerator: 0 non-empty days found across Watch 2R tables");
                return;
            }

            int insertErr = insertAchievements(records);
            Xp.log(TAG, "MindAndBodyAchievementGenerator: saved " + records.size()
                    + " achievements (err=" + insertErr + ") targets=[" + targetDisplay
                    + "] today={" + todaySummary + "}");

            if (insertErr == 0) {
                notifyUiRefresh(stressVmRef, vmStartMs, vmEndMs, achHistoryActRef);
            }
        } catch (Throwable t) {
            Xp.log(TAG, "MindAndBodyAchievementGenerator.syncInternal failed", t);
        } finally {
            sRunning.set(false);
        }
    }

    private static int proportionalScore(int val, int goal) {
        if (val <= 0 || goal <= 0) {
            return 0;
        }
        int s = (int) Math.round((Math.min(1.0d, (double) val / goal)) * 19.0d);
        return Math.max(1, Math.min(19, s));
    }

    private static void mergeSleepEntry(Map<Integer, int[]> sleepMap, int dateInt, int durMin, int bedMin) {
        int[] cur = sleepMap.get(dateInt);
        if (cur == null) {
            cur = new int[]{0, 0};
            sleepMap.put(dateInt, cur);
        }
        if (cur[0] <= 0 && durMin > 0) {
            cur[0] = durMin;
        }
        if (cur[1] <= 0 && bedMin > 0) {
            cur[1] = bedMin;
        }
    }

    private static int normalizeSleepMinutes(long raw) {
        if (raw <= 0L) {
            return 0;
        }
        // Defensive guard in case a variant stores seconds (> 1440 min * 2)
        if (raw > 2000L) {
            return (int) (raw / 60L);
        }
        return (int) raw;
    }

    private static int timestampToMinuteOfDay(long ts, ZoneId zone) {
        if (ts <= 0L) {
            return 0;
        }
        long ms = ts < 10_000_000_000L ? ts * 1000L : ts;
        try {
            ZonedDateTime zdt = Instant.ofEpochMilli(ms).atZone(zone);
            return zdt.getHour() * 60 + zdt.getMinute();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Set<Integer> parseGoalSet(String csv) {
        Set<Integer> set = new HashSet<>();
        if (csv == null || csv.isEmpty()) {
            return set;
        }
        String[] parts = csv.replace("[", "").replace("]", "").split(",");
        for (String p : parts) {
            try {
                String trimmed = p.trim();
                if (!trimmed.isEmpty()) {
                    set.add(Integer.parseInt(trimmed));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return set;
    }

    private static void notifyUiRefresh(final WeakReference<Object> stressVmRef,
                                        final long vmStartMs,
                                        final long vmEndMs,
                                        final WeakReference<Activity> achHistoryActRef) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (stressVmRef != null && vmStartMs > 0 && vmEndMs > 0) {
                    Object vm = stressVmRef.get();
                    if (vm != null) {
                        try {
                            Method m = vm.getClass().getDeclaredMethod("A", long.class, long.class);
                            m.setAccessible(true);
                            m.invoke(vm, vmStartMs, vmEndMs);
                            Xp.log(TAG, "MindAndBodyAchievementGenerator: refreshed StressDataAnalyzeVM");
                        } catch (Throwable t) {
                            Xp.log(TAG, "MindAndBodyAchievementGenerator: StressDataAnalyzeVM refresh failed", t);
                        }
                    }
                }
                if (achHistoryActRef != null) {
                    Activity act = achHistoryActRef.get();
                    if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                        try {
                            Method m = act.getClass().getDeclaredMethod("Ea");
                            m.setAccessible(true);
                            m.invoke(act);
                            Xp.log(TAG, "MindAndBodyAchievementGenerator: refreshed AchievementHistoryActivity");
                        } catch (Throwable t) {
                            Xp.log(TAG, "MindAndBodyAchievementGenerator: AchievementHistoryActivity refresh failed", t);
                        }
                    }
                }
            }
        });
    }

    private static int insertAchievements(List<Object> records) throws Exception {
        Class<?> insertOptClass = Xp.findClass("com.heytap.databaseengine.option.DataInsertOption");
        Constructor<?> optCtor = insertOptClass.getDeclaredConstructor();
        optCtor.setAccessible(true);
        Object opt = optCtor.newInstance();
        insertOptClass.getDeclaredMethod("setDataTable", int.class).invoke(opt, Integer.valueOf(1075));
        insertOptClass.getDeclaredMethod("setDatas", List.class).invoke(opt, records);

        Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
        Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
        Object ocd = apiClass.getDeclaredMethod("insertSportHealthData", insertOptClass).invoke(api, opt);

        Object bean = awaitOcd(ocd);
        if (bean == null) {
            return -999;
        }
        return toInt(Xp.callMethod(bean, "getErrorCode"));
    }

    private static List<?> readSportDataStats(String ssoid, long startMs, long endMs) {
        return readTable(ssoid, 1002, startMs, endMs, 0, 0, 0, 0, -2);
    }

    private static List<?> readTable(String ssoid, int table, long startMs, long endMs,
                                     int count, int sortOrder, int groupUnitType, int isParse, int sportMode) {
        try {
            Class<?> optClass = Xp.findClass("com.heytap.databaseengine.option.DataReadOption");
            Constructor<?> ctor = optClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object opt = ctor.newInstance();
            optClass.getDeclaredMethod("setSsoid", String.class).invoke(opt, ssoid);
            optClass.getDeclaredMethod("setDataTable", int.class).invoke(opt, Integer.valueOf(table));
            optClass.getDeclaredMethod("setStartTime", long.class).invoke(opt, Long.valueOf(startMs));
            optClass.getDeclaredMethod("setEndTime", long.class).invoke(opt, Long.valueOf(endMs));
            optClass.getDeclaredMethod("setSortOrder", int.class).invoke(opt, Integer.valueOf(sortOrder));
            if (groupUnitType > 0) {
                optClass.getDeclaredMethod("setGroupUnitType", int.class).invoke(opt, Integer.valueOf(groupUnitType));
            }
            if (isParse > 0) {
                optClass.getDeclaredMethod("setIsParse", int.class).invoke(opt, Integer.valueOf(isParse));
            }
            if (sportMode != -1) {
                optClass.getDeclaredMethod("setReadSportMode", int.class).invoke(opt, Integer.valueOf(sportMode));
            }
            if (count > 0) {
                optClass.getDeclaredMethod("setCount", int.class).invoke(opt, Integer.valueOf(count));
            }

            Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
            Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
            Object ocd = apiClass.getDeclaredMethod("readSportHealthData", optClass).invoke(api, opt);

            Object bean = awaitOcd(ocd);
            if (bean == null || toInt(Xp.callMethod(bean, "getErrorCode")) != 0) {
                return Collections.emptyList();
            }
            Object obj = Xp.callMethod(bean, "getObj");
            if (obj instanceof List<?>) {
                return (List<?>) obj;
            }
        } catch (Throwable t) {
            Xp.log(TAG, "MindAndBodyAchievementGenerator.readTable(" + table + ") failed", t);
        }
        return Collections.emptyList();
    }

    private static String readUserPreference(String ssoid, String mac, String key, String defVal) {
        String[] candidates = (mac != null && !mac.isEmpty() && mac.contains(":"))
                ? new String[]{mac + "/" + key, key}
                : new String[]{key};
        try {
            Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
            Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
            Method prefMethod = apiClass.getDeclaredMethod(
                    "getUserPreferenceNew", String.class, String.class, String.class, boolean.class);
            for (String candidateKey : candidates) {
                Object ocd = prefMethod.invoke(api, ssoid, candidateKey, "", Boolean.TRUE);
                Object bean = awaitOcd(ocd);
                if (bean != null && toInt(Xp.callMethod(bean, "getErrorCode")) == 0) {
                    Object obj = Xp.callMethod(bean, "getObj");
                    if (obj instanceof List<?> && !((List<?>) obj).isEmpty()) {
                        Object val = Xp.callMethod(((List<?>) obj).get(0), "getValue");
                        if (val != null && !String.valueOf(val).trim().isEmpty()) {
                            return String.valueOf(val).trim();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return defVal;
    }

    private static Object awaitOcd(Object ocd) throws Exception {
        if (ocd == null) {
            return null;
        }
        ClassLoader cl = Xp.getAppClassLoader();
        Class<?> ocdClass = Xp.findClass("com.oplus.aiunit.vision.ocd");
        Class<?> bedClass = Xp.findClass("com.oplus.aiunit.vision.bed");

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Object> resultRef = new AtomicReference<>(null);
        final AtomicReference<Object> dispRef = new AtomicReference<>(null);

        Object observer = Proxy.newProxyInstance(cl, new Class<?>[]{bedClass}, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String m = method.getName();
                if ("onSubscribe".equals(m) && args != null && args.length > 0) {
                    dispRef.set(args[0]);
                } else if ("onNext".equals(m)) {
                    if (args != null && args.length > 0) {
                        resultRef.set(args[0]);
                    }
                    disposeQuietly(dispRef.get());
                    latch.countDown();
                } else if ("onError".equals(m) || "onComplete".equals(m)) {
                    disposeQuietly(dispRef.get());
                    latch.countDown();
                }
                return null;
            }
        });

        ocdClass.getDeclaredMethod("subscribe", bedClass).invoke(ocd, observer);
        latch.await(QUERY_TIMEOUT_SEC, TimeUnit.SECONDS);
        return resultRef.get();
    }

    private static void disposeQuietly(Object disposable) {
        if (disposable == null) {
            return;
        }
        try {
            if (!Boolean.TRUE.equals(Xp.callMethod(disposable, "isDisposed"))) {
                Xp.callMethod(disposable, "dispose");
            }
        } catch (Throwable ignored) {
        }
    }

    private static String resolveSsoid() {
        try {
            Class<?> bmClass = Xp.findClass("com.oplus.aiunit.vision.bm");
            Object account = bmClass.getDeclaredMethod("a").invoke(null);
            if (account != null) {
                Object s = Xp.callMethod(account, "getSsoid");
                if (s != null && !String.valueOf(s).isEmpty()) {
                    return String.valueOf(s);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> mz4Class = Xp.findClass("com.oplus.aiunit.vision.mz4");
            Method h = mz4Class.getDeclaredMethod("h");
            h.setAccessible(true);
            Object s = h.invoke(null);
            return s == null ? null : String.valueOf(s);
        } catch (Throwable t) {
            Xp.log(TAG, "MindAndBodyAchievementGenerator.resolveSsoid failed", t);
            return null;
        }
    }

    private static String[] resolveDevice() {
        String mac = "";
        String name = "OnePlus Watch 2R";
        try {
            Class<?> lo4Class = Xp.findClass("com.oplus.aiunit.vision.lo4");
            Field f = lo4Class.getDeclaredField("b");
            f.setAccessible(true);
            Object mgr = f.get(null);
            if (mgr != null) {
                Object macObj = Xp.callMethod(mgr, "getCurrActiveMac");
                if (macObj != null) {
                    mac = String.valueOf(macObj);
                }
                Object devInfo = Xp.callMethod(mgr, "h");
                if (devInfo != null) {
                    Object nameObj = Xp.callMethod(devInfo, "getName");
                    if (nameObj != null && !String.valueOf(nameObj).isEmpty()) {
                        name = String.valueOf(nameObj);
                    }
                    if (mac.isEmpty()) {
                        Object m2 = Xp.callMethod(devInfo, "getMac");
                        if (m2 != null) {
                            mac = String.valueOf(m2);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Xp.log(TAG, "MindAndBodyAchievementGenerator.resolveDevice failed", t);
        }
        return new String[]{mac, name};
    }

    private static int wellnessToState(int wellness) {
        if (wellness <= 25) return 1;
        if (wellness <= 50) return 2;
        if (wellness <= 75) return 3;
        return 4;
    }

    private static int toDateInt(LocalDate d) {
        return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
    }

    private static int toInt(Object val) {
        return val instanceof Number ? ((Number) val).intValue() : 0;
    }

    private static long toLong(Object val) {
        return val instanceof Number ? ((Number) val).longValue() : 0L;
    }

    private static int parseIntOrDefault(String s, int def) {
        if (s == null || s.isEmpty()) {
            return def;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static final class SportDay {
        int step;
        int stepGoal;
        int activityCount;
        int activityCountGoal;
        int exercise;
        int exerciseGoal;
        int calorie;
        int calorieGoal;
    }
}
