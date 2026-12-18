package com.brq.tiquan;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** 极简反射工具：避免直接编译期依赖 rikka.shizuku 具体类，也规避 Java 8 API */
public final class Reflect {

    public interface Inv {
        Object invoke(String method, Object[] args);
    }

    private Reflect() { }

    public static Class<?> cls(String name) {
        try { return Class.forName(name); } catch (Throwable t) { return null; }
    }

    public static Object callStatic(String cls, String method) throws Exception {
        return Class.forName(cls).getMethod(method).invoke(null);
    }

    public static Object callStatic(String cls, String method, Class<?>[] pt, Object[] args) throws Exception {
        return Class.forName(cls).getMethod(method, pt).invoke(null, args);
    }

    public static void callStaticVoid(String cls, String method, Class<?>[] pt, Object[] args) throws Exception {
        Class.forName(cls).getMethod(method, pt).invoke(null, args);
    }

    public static void callStaticVoid(String cls, String method) throws Exception {
        Class.forName(cls).getMethod(method).invoke(null);
    }

    public static Object call(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    public static Object call(Object target, String method, Class<?>[] pt, Object[] args) throws Exception {
        return target.getClass().getMethod(method, pt).invoke(target, args);
    }

    public static Object proxy(String ifaceName, final Inv h) throws Exception {
        Class<?> iface = Class.forName(ifaceName);
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface},
                new InvocationHandler() {
                    @Override public Object invoke(Object p, Method m, Object[] a) {
                        Object r = h.invoke(m.getName(), a);
                        Class<?> rt = m.getReturnType();
                        if (r == null && rt == boolean.class) return Boolean.FALSE;
                        if (r == null && rt == int.class) return Integer.valueOf(0);
                        if (r == null && rt == void.class) return null;
                        return r;
                    }
                });
    }
}
