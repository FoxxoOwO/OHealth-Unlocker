package dev.ohealth.unlocker;

import android.util.Log;

import io.github.libxposed.api.XposedInterface;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Small helper layer on top of the libxposed API used by all features.
 *
 * Everything here is deliberately dependency-free (android.jar + libxposed stubs only)
 * and compiles with -source 8 -target 8.
 */
public final class Xp {

    public static final String TAG = "OHealthUnlocker";

    private static volatile XposedInterface sXp;
    private static volatile ClassLoader sCl;

    private Xp() {
    }

    /** Store the framework interface and the class loader that can see the target app. */
    public static void init(XposedInterface xp, ClassLoader appCl) {
        sXp = xp;
        sCl = appCl;
    }

    /** Replace the app class loader once a Package(Ready/Loaded) callback supplies it. */
    public static void setAppClassLoader(ClassLoader cl) {
        if (cl != null) {
            sCl = cl;
        }
    }

    public static ClassLoader getAppClassLoader() {
        return sCl;
    }

    public static void log(String tag, String msg) {
        String t = tag != null ? tag : TAG;
        try {
            Log.i(t, msg);
        } catch (Throwable ignored) {
        }
        try {
            XposedInterface xp = sXp;
            if (xp != null) {
                xp.log(Log.INFO, t, msg);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void log(String tag, String msg, Throwable tr) {
        String t = tag != null ? tag : TAG;
        try {
            Log.e(t, msg, tr);
        } catch (Throwable ignored) {
        }
        try {
            XposedInterface xp = sXp;
            if (xp != null) {
                xp.log(Log.ERROR, t, msg, tr);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Load a target class without running its static initializer (initialize = false).
     */
    public static Class<?> findClass(String name) throws ClassNotFoundException {
        ClassLoader cl = sCl;
        if (cl == null) {
            cl = Xp.class.getClassLoader();
        }
        return Class.forName(name, false, cl);
    }

    /**
     * Base hooker: {@link #before} may return {@link #PROCEED} to run the original
     * method; {@link #after} gets the original result (or the before-result) and
     * returns the value that is handed back to the caller.
     */
    public static class MethodHook implements XposedInterface.Hooker {

        public static final Object PROCEED = new Object();

        public Object before(XposedInterface.Chain chain) throws Throwable {
            return PROCEED;
        }

        public Object after(XposedInterface.Chain chain, Object result) throws Throwable {
            return result;
        }

        @Override
        public final Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object beforeResult = before(chain);
            Object result = beforeResult == PROCEED ? chain.proceed() : beforeResult;
            return after(chain, result);
        }
    }

    /** Hook one exact method. Returns true on success. */
    public static boolean hookMethod(Class<?> cls, String name, Class<?>[] params, MethodHook hook) {
        try {
            Method m = findMethodExact(cls, name, params);
            sXp.hook(m).intercept(hook);
            return true;
        } catch (Throwable t) {
            log(TAG, "hookMethod failed: " + cls.getName() + "#" + name, t);
            return false;
        }
    }

    /**
     * Hook a boolean-returning method to always return {@code true}, logging the first hit.
     */
    public static boolean hookTrue(String className, String methodName, Class<?>[] params, final String label) {
        try {
            final java.util.concurrent.atomic.AtomicBoolean logged = new java.util.concurrent.atomic.AtomicBoolean();
            MethodHook hook = new MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (logged.compareAndSet(false, true)) {
                        log(TAG, label + " -> TRUE (orig=" + result + ")");
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = hookMethod(findClass(className), methodName, params, hook);
            log(TAG, "hook " + className + "#" + methodName + ": " + (ok ? "OK" : "FAILED"));
            return ok;
        } catch (Throwable t) {
            log(TAG, "hook " + className + "#" + methodName + ": FAILED", t);
            return false;
        }
    }

    private static Method findMethodExact(Class<?> cls, String name, Class<?>[] params) throws NoSuchMethodException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(cls.getName() + "#" + name);
    }

    /** Hook every declared method with the given name. Returns the number hooked. */
    public static int hookAllMethods(Class<?> cls, String name, MethodHook hook) {
        int count = 0;
        try {
            for (Method m : cls.getDeclaredMethods()) {
                if (!m.getName().equals(name)) {
                    continue;
                }
                try {
                    sXp.hook(m).intercept(hook);
                    count++;
                } catch (Throwable t) {
                    log(TAG, "hookAllMethods failed: " + cls.getName() + "#" + name, t);
                }
            }
            if (count == 0) {
                log(TAG, "hookAllMethods found no method: " + cls.getName() + "#" + name);
            }
        } catch (Throwable t) {
            log(TAG, "hookAllMethods failed: " + cls.getName() + "#" + name, t);
        }
        return count;
    }

    /** Reflective method call; returns null when anything goes wrong. */
    public static Object callMethod(Object obj, String name, Object... args) {
        if (obj == null) {
            return null;
        }
        try {
            Class<?>[] types = new Class<?>[args.length];
            for (int i = 0; i < args.length; i++) {
                types[i] = args[i] == null ? Object.class : args[i].getClass();
            }
            Method m = findMethod(obj.getClass(), name, types);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return m.invoke(obj, args);
        } catch (Throwable t) {
            log(TAG, "callMethod failed: " + name, t);
            return null;
        }
    }

    /** Reflective field read, walking up the class hierarchy; null when absent. */
    public static Object getObjectField(Object obj, String name) {
        if (obj == null) {
            return null;
        }
        try {
            Class<?> c = obj.getClass();
            while (c != null) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(obj);
                } catch (NoSuchFieldException ignored) {
                    c = c.getSuperclass();
                }
            }
            return null;
        } catch (Throwable t) {
            log(TAG, "getObjectField failed: " + name, t);
            return null;
        }
    }

    /** Reflective static field read; null when absent. */
    public static Object getStaticObjectField(String className, String name) {
        try {
            Class<?> c = findClass(className);
            while (c != null) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(null);
                } catch (NoSuchFieldException ignored) {
                    c = c.getSuperclass();
                }
            }
            return null;
        } catch (Throwable t) {
            log(TAG, "getStaticObjectField failed: " + className + "#" + name, t);
            return null;
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>[] types) {
        Class<?> c = cls;
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length != types.length) {
                    continue;
                }
                boolean match = true;
                for (int i = 0; i < p.length; i++) {
                    if (types[i] == Object.class || !wrap(p[i]).isAssignableFrom(types[i])) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) {
            return c;
        }
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        if (c == byte.class) return Byte.class;
        if (c == char.class) return Character.class;
        if (c == short.class) return Short.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == void.class) return Void.class;
        return c;
    }
}
