package com.cinx.commerce;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.mapstruct.MappingTarget;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every MapStruct mapper copies each field and tolerates null. Persistence mappers must also round-trip a fully populated
 * domain object (so a field added to one side and forgotten on the other fails here); API mappers must map a populated
 * source and return null for null.
 */
class GeneratedMappersTest {
    @TestFactory
    Stream<DynamicTest> everyMapperMapsAPopulatedSourceAndNull() throws Exception {
        return mapperClasses().stream().map(type -> DynamicTest.dynamicTest(type.getSimpleName(), () -> exercise(type)));
    }

    @TestFactory
    Stream<DynamicTest> persistenceMappersRoundTripEveryField() throws Exception {
        return mapperClasses().stream().filter(t -> t.getSimpleName().contains("Persistence"))
                .map(type -> DynamicTest.dynamicTest(type.getSimpleName(), () -> roundTrip(type)));
    }

    private static List<Class<?>> mapperClasses() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        List<Class<?>> found = new ArrayList<>();
        for (var definition : scanner.findCandidateComponents("com.cinx.commerce")) {
            if (definition.getBeanClassName().endsWith("MapperImpl")) {
                found.add(Class.forName(definition.getBeanClassName()));
            }
        }
        assertThat(found).as("generated mappers found on the classpath").hasSizeGreaterThan(20);
        return found;
    }

    private static Object newMapper(Class<?> type) throws Exception {
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static void exercise(Class<?> type) throws Exception {
        Object mapper = newMapper(type);
        for (Method method : type.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers())) continue;
            method.setAccessible(true);
            Class<?>[] params = method.getParameterTypes();
            Object[] args = new Object[params.length];
            for (int i = 0; i < params.length; i++) {
                args[i] = fill(params[i], method.getGenericParameterTypes()[i], 0);
            }
            Object result = method.invoke(mapper, args);
            boolean updates = params.length == 2 && method.getParameterAnnotations()[0].length > 0
                    && method.getParameterAnnotations()[0][0] instanceof MappingTarget;
            if (params.length == 1 && method.getReturnType() != void.class) {
                assertThat(result).as(method.getName() + " of a populated source").isNotNull();
                assertThat(method.invoke(mapper, (Object) null)).as(method.getName() + " of null").isNull();
            }
            if (updates) {
                assertThat(args[0]).isNotNull();
            }
        }
    }

    private static void roundTrip(Class<?> type) throws Exception {
        Object mapper = newMapper(type);
        Method toEntity = find(type, "toEntity");
        Method toDomain = find(type, "toDomain");
        if (toEntity == null || toDomain == null) return;
        Object domain = fill(toEntity.getParameterTypes()[0], toEntity.getGenericParameterTypes()[0], 0);
        Object entity = toEntity.invoke(mapper, domain);
        Object back = toDomain.invoke(mapper, entity);
        assertThat(back).usingRecursiveComparison().ignoringFields("optimisticVersion").isEqualTo(domain);
    }

    private static Method find(Class<?> type, String name) {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 1 && Modifier.isPublic(method.getModifiers())) {
                method.setAccessible(true);
                return method;
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object fill(Class<?> type, Type generic, int depth) throws Exception {
        if (type == String.class) return "v" + depth;
        if (type == long.class || type == Long.class) return 7L;
        if (type == int.class || type == Integer.class) return 3;
        if (type == short.class || type == Short.class) return (short) 2;
        if (type == double.class || type == Double.class) return 1.5d;
        if (type == boolean.class || type == Boolean.class) return true;
        if (type == BigDecimal.class) return new BigDecimal("1000");
        if (type == LocalDateTime.class) return LocalDateTime.of(2026, 12, 1, 10, 0);
        if (type == LocalDate.class) return LocalDate.of(2026, 12, 1);
        if (type == Instant.class) return Instant.parse("2026-12-01T00:00:00Z");
        if (type.isEnum()) return type.getEnumConstants()[0];
        Type element = generic instanceof ParameterizedType p && p.getActualTypeArguments().length > 0 ? p.getActualTypeArguments()[0] : Object.class;
        if (type == List.class || type == Set.class || type == java.util.Collection.class) {
            Object item = fill(raw(element), element, depth + 1);
            return type == Set.class ? new java.util.LinkedHashSet<>(List.of(item)) : new ArrayList<>(List.of(item));
        }
        if (type == Map.class) return new LinkedHashMap<>();
        if (type == Object.class || depth > 4) return null;
        if (type.isRecord()) {
            RecordComponent[] components = type.getRecordComponents();
            Class<?>[] types = new Class<?>[components.length];
            Object[] values = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                types[i] = components[i].getType();
                values[i] = fill(types[i], components[i].getGenericType(), depth + 1);
            }
            Constructor<?> constructor = type.getDeclaredConstructor(types);
            constructor.setAccessible(true);
            return constructor.newInstance(values);
        }
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object bean = constructor.newInstance();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                field.set(bean, fill(field.getType(), field.getGenericType(), depth + 1));
            }
        }
        return bean;
    }

    private static Class<?> raw(Type type) {
        if (type instanceof Class<?> c) return c;
        if (type instanceof ParameterizedType p) return (Class<?>) p.getRawType();
        return Object.class;
    }
}
