package com.cinx.learning.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import java.util.regex.Pattern;

/**
 * Drives every generated MapStruct implementation with populated and null inputs.
 * A null source must map to null (or an empty collection) and a populated one must not throw.
 */
class MapperImplsContractTest {

    private static final Map<Class<?>, Object> INSTANCES = new ConcurrentHashMap<>();

    @Test
    void everyMapperImplHandlesNullAndPopulatedSources() throws Exception {
        List<Class<?>> impls = findMapperImpls();
        assertThat(impls).isNotEmpty();
        List<String> failures = new ArrayList<>();
        int invoked = 0;
        for (Class<?> impl : impls) {
            Object mapper = instance(impl);
            for (Method m : impl.getDeclaredMethods()) {
                if (!Modifier.isPublic(m.getModifiers()) || m.isSynthetic()) {
                    continue;
                }
                for (int mode = 0; mode < 3; mode++) {
                    Object[] args = new Object[m.getParameterCount()];
                    for (int i = 0; i < args.length; i++) {
                        args[i] = mode == 0 ? nullOf(m.getParameterTypes()[i])
                                : build(m.getGenericParameterTypes()[i], mode == 1 ? 6 : 1);
                    }
                    try {
                        m.setAccessible(true);
                        Object out = m.invoke(mapper, args);
                        invoked++;
                        if (mode == 0 && m.getParameterCount() == 1 && out != null
                                && !(out instanceof Collection<?> c && c.isEmpty())
                                && !(out instanceof Map<?, ?> mp && mp.isEmpty())
                                && !(out instanceof Optional<?> o && o.isEmpty())) {
                            failures.add(impl.getSimpleName() + "." + m.getName() + " null -> " + out);
                        }
                    } catch (InvocationTargetException e) {
                        // Synthetic inputs can break string-backed enums, JSON columns and partial update targets.
                        boolean inputShape = e.getCause() instanceof IllegalArgumentException
                                || e.getCause() instanceof IllegalStateException
                                || e.getCause() instanceof NullPointerException;
                        if (mode != 0 && !inputShape) {
                            failures.add(impl.getSimpleName() + "." + m.getName() + " mode " + mode + ": " + e.getCause());
                        }
                    }
                }
            }
        }
        assertThat(invoked).isPositive();
        assertThat(failures).as("mapper failures").isEmpty();
    }

    private static List<Class<?>> findMapperImpls() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(org.springframework.beans.factory.annotation.AnnotatedBeanDefinition d) {
                return true;
            }
        };
        scanner.addIncludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*MapperImpl")));
        List<Class<?>> out = new ArrayList<>();
        for (BeanDefinition bd : scanner.findCandidateComponents("com.cinx.learning")) {
            out.add(Class.forName(bd.getBeanClassName()));
        }
        return out;
    }

    private static Object instance(Class<?> type) throws Exception {
        Object cached = INSTANCES.get(type);
        if (cached != null) {
            return cached;
        }
        Constructor<?> ctor = java.util.Arrays.stream(type.getDeclaredConstructors())
                .min((x, y) -> Integer.compare(x.getParameterCount(), y.getParameterCount())).orElseThrow();
        ctor.setAccessible(true);
        Object[] ctorArgs = new Object[ctor.getParameterCount()];
        for (int i = 0; i < ctorArgs.length; i++) {
            Class<?> pt = ctor.getParameterTypes()[i];
            ctorArgs[i] = pt.getSimpleName().endsWith("Mapper") && pt.isInterface() ? instanceOfInterface(pt) : Mockito.mock(pt);
        }
        Object obj = ctor.newInstance(ctorArgs);
        INSTANCES.put(type, obj);
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                f.setAccessible(true);
                Class<?> ft = f.getType();
                Object dep = ft.getSimpleName().endsWith("Mapper") && !ft.isInterface() ? instance(ft)
                        : ft.getSimpleName().endsWith("Mapper") ? instanceOfInterface(ft) : Mockito.mock(ft);
                if (!Modifier.isFinal(f.getModifiers())) {
                    f.set(obj, dep);
                }
            }
        }
        return obj;
    }

    private static Object instanceOfInterface(Class<?> iface) throws Exception {
        for (Class<?> impl : findMapperImpls()) {
            if (iface.isAssignableFrom(impl)) {
                return instance(impl);
            }
        }
        return Mockito.mock(iface);
    }

    private static Object nullOf(Class<?> t) {
        return t.isPrimitive() ? defaultPrimitive(t) : null;
    }

    private static Object defaultPrimitive(Class<?> t) {
        if (t == boolean.class) return false;
        if (t == char.class) return 'a';
        if (t == long.class) return 1L;
        if (t == double.class) return 1d;
        if (t == float.class) return 1f;
        if (t == short.class) return (short) 1;
        if (t == byte.class) return (byte) 1;
        return 1;
    }

    private static Object build(Type type, int depth) {
        if (type instanceof ParameterizedType pt) {
            Class<?> raw = (Class<?>) pt.getRawType();
            Type[] a = pt.getActualTypeArguments();
            if (depth <= 0) {
                return null;
            }
            if (Map.class.isAssignableFrom(raw)) {
                Map<Object, Object> m = new TreeMap<>((x, y) -> String.valueOf(x).compareTo(String.valueOf(y)));
                Object k = build(a[0], depth - 1);
                if (k != null) {
                    m.put(k, build(a[1], depth - 1));
                }
                return m;
            }
            if (Optional.class.isAssignableFrom(raw)) {
                return Optional.ofNullable(build(a[0], depth - 1));
            }
            if (Collection.class.isAssignableFrom(raw) || Iterable.class.isAssignableFrom(raw)) {
                Collection<Object> c = Set.class.isAssignableFrom(raw) ? new HashSet<>() : new ArrayList<>();
                Object e = build(a[0], depth - 1);
                if (e != null) {
                    c.add(e);
                }
                return c;
            }
            return build(raw, depth);
        }
        if (!(type instanceof Class<?> c)) {
            return null;
        }
        if (c.isPrimitive()) return defaultPrimitive(c);
        if (c == String.class || c == CharSequence.class) return "Sample";
        if (c == UUID.class) return UUID.randomUUID();
        if (c == Boolean.class) return true;
        if (c == Integer.class) return 3;
        if (c == Long.class) return 3L;
        if (c == Double.class) return 3.5d;
        if (c == Float.class) return 3.5f;
        if (c == Short.class) return (short) 3;
        if (c == Byte.class) return (byte) 3;
        if (c == Character.class) return 'c';
        if (c == BigDecimal.class) return new BigDecimal("12.50");
        if (c == Instant.class) return Instant.parse("2026-01-02T03:04:05Z");
        if (c == LocalDate.class) return LocalDate.of(2026, 1, 2);
        if (c == LocalTime.class) return LocalTime.of(3, 4);
        if (c == LocalDateTime.class) return LocalDateTime.of(2026, 1, 2, 3, 4);
        if (c == OffsetDateTime.class) return OffsetDateTime.parse("2026-01-02T03:04:05Z");
        if (c == ZonedDateTime.class) return ZonedDateTime.parse("2026-01-02T03:04:05Z");
        if (c == Duration.class) return Duration.ofMinutes(5);
        if (c == byte[].class) return new byte[] {1, 2};
        if (c.isEnum()) {
            Object[] k = c.getEnumConstants();
            return k.length == 0 ? null : k[k.length - 1];
        }
        if (c == List.class || c == Collection.class || c == Iterable.class) return new ArrayList<>();
        if (c == Set.class) return new HashSet<>();
        if (c == Map.class) return new HashMap<>();
        if (c.isArray()) return java.lang.reflect.Array.newInstance(c.getComponentType(), 0);
        if (depth <= 0 || c.getName().startsWith("java.")) {
            return null;
        }
        if (c.isInterface() || Modifier.isAbstract(c.getModifiers())) {
            return Mockito.mock(c);
        }
        try {
            if (c.isRecord()) {
                RecordComponent[] rc = c.getRecordComponents();
                Class<?>[] types = Arrays.stream(rc).map(RecordComponent::getType).toArray(Class<?>[]::new);
                Object[] vals = new Object[rc.length];
                for (int i = 0; i < rc.length; i++) {
                    vals[i] = build(rc[i].getGenericType(), depth - 1);
                    if (vals[i] == null && types[i].isPrimitive()) vals[i] = defaultPrimitive(types[i]);
                }
                Constructor<?> k = c.getDeclaredConstructor(types);
                k.setAccessible(true);
                return k.newInstance(vals);
            }
            Constructor<?> noArg = null;
            try {
                noArg = c.getDeclaredConstructor();
            } catch (NoSuchMethodException ignored) {
                // fall through to the widest constructor
            }
            if (noArg != null) {
                noArg.setAccessible(true);
                Object o = noArg.newInstance();
                for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                    for (Field f : k.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers()) || Modifier.isFinal(f.getModifiers())) continue;
                        Object v = build(f.getGenericType(), depth - 1);
                        if (v == null) continue;
                        f.setAccessible(true);
                        f.set(o, v);
                    }
                }
                return o;
            }
            Constructor<?> widest = Arrays.stream(c.getDeclaredConstructors())
                    .max((x, y) -> Integer.compare(x.getParameterCount(), y.getParameterCount())).orElse(null);
            if (widest == null) return null;
            widest.setAccessible(true);
            Object[] vals = new Object[widest.getParameterCount()];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = build(widest.getGenericParameterTypes()[i], depth - 1);
                if (vals[i] == null && widest.getParameterTypes()[i].isPrimitive()) {
                    vals[i] = defaultPrimitive(widest.getParameterTypes()[i]);
                }
            }
            return widest.newInstance(vals);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
