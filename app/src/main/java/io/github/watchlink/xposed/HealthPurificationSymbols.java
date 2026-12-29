package io.github.watchlink.xposed;

import android.accounts.Account;
import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import io.github.watchlink.compat.HostContract;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Health 17.0.10.330 and 17.0.11.300, respectively. Several old names still resolve with
 * opposite effects, so select each family as a unit before installing any of its hooks.
 * Only inspect declarations on the host's defining loader during early application startup.
 */
record HealthPurificationSymbols(Main main, String monitor, Telemetry telemetry, Alive alive,
                                 Update update, Plan plan, Schedule schedule, Sensor sensor) {
    record Main(String idle, String activities, String recentlyUsed) {}
    record Telemetry(String owner, String enqueue) {}
    record Alive(String owner, String init, String immediate, String periodic) {}
    record Update(String owner, String check, String auto, String manual, String battery) {}
    record Plan(String source, String sourceMethod, String queue, String work, String query, String starts,
                String runPlan, String runCallback, String intCallback) {}
    record Schedule(String step, String cloud, String preAlarm, String alarm,
                    String menstrual, String drink, String diet, String xiaomi) {}
    record Sensor(String singleton, String handler, String running, String start, String stop,
                  String userStop, String standStart) {}

    static final HealthPurificationSymbols HEALTH_17010330 = new HealthPurificationSymbols(
            new Main("a", "b", "d"), "b", new Telemetry("nfh", "d"), new Alive("ixv", "a", "c", "c"),
            new Update("owa", "d", "b", "c", "d"),
            new Plan("htt", "o", "f", "e", "d", "c", "rov", "$5", "$4"),
            new Schedule("a", "d", "a", "e", "e", "c", "b", "a"),
            new Sensor("a", "bq", "ak", "at", "au", "p", "b"));
    static final HealthPurificationSymbols HEALTH_17011300 = new HealthPurificationSymbols(
            new Main("b", "d", "a"), "d", new Telemetry("nfk", "e"), new Alive("ixw", "e", "a", "e"),
            new Update("owi", "b", "a", "e", "b"),
            new Plan("htw", "o", "g", "a", "e", "a", "rpe", "$1", "$3"),
            new Schedule("d", "b", "d", "e", "b", "d", "b", "b"),
            new Sensor("a", "bp", "aj", "av", "at", "q", "b"));
    static final Telemetry TELEMETRY_17011310 = new Telemetry("nfl", "b");
    static final Alive ALIVE_17011310 = new Alive("ixx", "d", "c", "e");
    static final Update UPDATE_17011310 = new Update("owm", "a", "e", "d", "a");
    static final Plan PLAN_17011310 = new Plan("hty", "m", "g", "c", "d", "c", "rpe", "$1", "$4");
    static final Schedule SCHEDULE_17011310 = new Schedule("b", "d", "e", "c", "c", "c", "c", "c");
    static final Sensor SENSOR_17011310 = new Sensor("b", "bo", "am", "ax", "au", "r", "d");

    static final String UPDATE_SERVICE = "com.huawei.hwversionmgr.utils.service.UpdateService";
    static final String ALARM = "com.huawei.health.manager.util.UploadStaticAlarmUtil";
    static final String MENSTRUAL = "com.huawei.health.ui.notification.utils.MenstrualWidgetWorkManager";
    static final String DIET = "com.huawei.health.ui.notification.utils.DietRecordWidgetWorkManager";
    static final String DRINK = "com.huawei.health.util.DrinkWaterWidgetWorkManager";
    static final String XIAOMI = "com.huawei.health.ui.notification.utils.XiaomiWidgetWorkManager";

    static Main main(Class<?> base) throws ReflectiveOperationException {
        return unique(HEALTH_17010330.main, HEALTH_17011300.main, s -> {
            requireStatic(base, s.activities, Activity[].class);
            requireStatic(base, s.idle, boolean.class, long.class);
            requireStatic(base, s.recentlyUsed, boolean.class, long.class);
        });
    }

    static String monitor(Class<?> type) throws ReflectiveOperationException {
        return unique(HEALTH_17010330.monitor, HEALTH_17011300.monitor,
                name -> HostContract.declaredInstance(type, name, boolean.class));
    }

    static Telemetry telemetry(HealthPurificationBridge host) throws ReflectiveOperationException {
        return unique(java.util.List.of(HEALTH_17010330.telemetry, HEALTH_17011300.telemetry, TELEMETRY_17011310), s ->
                requireStatic(host.type(s.owner), s.enqueue, void.class,
                        Context.class, String.class, String.class, String.class));
    }

    static Alive alive(HealthPurificationBridge host) throws ReflectiveOperationException {
        return unique(java.util.List.of(HEALTH_17010330.alive, HEALTH_17011300.alive, ALIVE_17011310), s -> {
            var type = host.type(s.owner);
            requireStatic(type, s.init, void.class, Context.class);
            requireStatic(type, s.immediate, void.class);
            requireStatic(type, s.periodic, void.class, Account.class);
        });
    }

    static String webviewPreload(Class<?> type) throws ReflectiveOperationException {
        return unique(java.util.List.of("a", "e"), name -> {
            var method = type.getDeclaredMethod(name, Context.class);
            if (!Modifier.isPublic(method.getModifiers()) || !Modifier.isStatic(method.getModifiers())
                    || method.getReturnType() != void.class) {
                throw new NoSuchMethodException(name);
            }
        });
    }

    static Update update(HealthPurificationBridge host) throws ReflectiveOperationException {
        var service = host.type(UPDATE_SERVICE);
        return unique(java.util.List.of(HEALTH_17010330.update, HEALTH_17011300.update, UPDATE_17011310), s -> {
            requireStatic(host.type(s.owner), s.check, boolean.class);
            // The former auto-update method now checks battery level. Keep the manual path intact.
            HostContract.declaredInstance(service, s.auto, boolean.class);
            HostContract.declaredInstance(service, s.manual, boolean.class);
            HostContract.declaredInstance(service, s.battery, boolean.class);
        });
    }

    static Plan plan(HealthPurificationBridge host) throws ReflectiveOperationException {
        var service = host.type(HealthPlanIdleRelease.SERVICE);
        var plan = host.type("com.huawei.basefitnessadvice.model.intplan.IntPlan");
        return unique(java.util.List.of(HEALTH_17010330.plan, HEALTH_17011300.plan, PLAN_17011310), s -> {
            var source = host.type(s.source);
            HostContract.declaredInstance(source, "startSendIntelligentPlan", void.class);
            HostContract.declaredInstance(source, s.sourceMethod, void.class);
            requireField(service, s.starts, AtomicInteger.class);
            requireField(service, "d", Handler.class);
            HostContract.declaredInstance(service, s.queue, void.class);
            HostContract.declaredInstance(service, s.query, plan);
            if (!HostContract.declaredInstance(service, s.work, void.class).isSynthetic())
                throw new NoSuchMethodException("PlanSendService worker");
        });
    }

    static Schedule schedule(HealthPurificationBridge host) throws ReflectiveOperationException {
        return unique(java.util.List.of(HEALTH_17010330.schedule, HEALTH_17011300.schedule, SCHEDULE_17011310), s -> {
            requireStatic(host.type(HealthPurificationPolicy.STEP_MANAGER), s.step, void.class);
            requireStatic(host.type(HealthPurificationPolicy.CLOUD_MANAGER), s.cloud, void.class);
            requireStatic(host.type(ALARM), s.preAlarm, void.class, Context.class, long.class);
            requireStatic(host.type(ALARM), s.alarm, void.class, Context.class, long.class);
            requireStatic(host.type(XIAOMI), s.xiaomi, void.class, boolean.class);
            requireStatic(host.type(DRINK), s.drink, void.class);
            requireStatic(host.type(MENSTRUAL), s.menstrual, void.class);
            requireStatic(host.type(DIET), s.diet, void.class);
        });
    }

    static Sensor sensor(Class<?> type) throws ReflectiveOperationException {
        // at() changed from start to stop. A method-only fallback would suppress native stops.
        return unique(java.util.List.of(HEALTH_17010330.sensor, HEALTH_17011300.sensor, SENSOR_17011310), s -> {
            var instance = type.getDeclaredField(s.singleton);
            if (!Modifier.isStatic(instance.getModifiers()) || instance.getType() != type)
                throw new NoSuchFieldException("LogicalStepCounter singleton");
            requireField(type, s.handler, Handler.class);
            requireField(type, s.running, boolean.class);
            if (!Modifier.isPrivate(HostContract.declaredInstance(type, s.start, void.class).getModifiers())
                    || !Modifier.isPrivate(HostContract.declaredInstance(type, s.stop, void.class).getModifiers())
                    || !Modifier.isPublic(HostContract.declaredInstance(type, s.userStop, void.class).getModifiers()))
                throw new NoSuchMethodException("LogicalStepCounter lifecycle");
        });
    }

    private static void requireStatic(Class<?> type, String name, Class<?> returns, Class<?>... args)
            throws NoSuchMethodException {
        var method = type.getDeclaredMethod(name, args);
        if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != returns)
            throw new NoSuchMethodException(name);
    }

    private static void requireField(Class<?> type, String name, Class<?> expected) throws NoSuchFieldException {
        var field = type.getDeclaredField(name);
        if (Modifier.isStatic(field.getModifiers()) || field.getType() != expected) throw new NoSuchFieldException(name);
    }

    private interface Check<T> { void verify(T candidate) throws ReflectiveOperationException; }

    private static <T> T unique(T first, T second, Check<T> check) throws NoSuchMethodException {
        return unique(java.util.List.of(first, second), check);
    }

    private static <T> T unique(java.util.List<T> candidates, Check<T> check) throws NoSuchMethodException {
        T result = null;
        for (T candidate : candidates) {
            try { check.verify(candidate); }
            catch (ReflectiveOperationException ignored) { continue; }
            if (result != null) throw new NoSuchMethodException("Ambiguous Health contract");
            result = candidate;
        }
        if (result == null) throw new NoSuchMethodException("Unsupported Health contract");
        return result;
    }

}
