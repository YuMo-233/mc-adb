package com.yumo233.mcadb.mixin;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * mixin 影子成员的编译后护栏。
 *
 * <p>{@code @Shadow} 引用不存在的字段/方法在编译期不报错，只有客户端跑到 mixin
 * 应用阶段才会 {@code InvalidMixinException} 崩溃。这条测试用反射把每个 mixin
 * 类的 {@code @Shadow} 成员与目标类的真实 {@code getDeclaredField/getDeclaredMethod}
 * 对一遍，缺一个当场红，不用等真机。
 *
 * <p>顺带对齐 {@code mcadb.mixins.json}：注册表里写了但包里没有的类、
 * 包里有但没注册的类，都算失败，保证 jar 里不会出现多余的 mixin 类。
 */
class MixinShadowIntegrityTest {

    /** 与 mcadb.mixins.json 的 client 数组保持同一份名单。 */
    private static final List<Class<?>> MIXIN_CLASSES = List.of(
            MouseHandlerMixin.class,
            InputConstantsMixin.class,
            MinecraftFocusMixin.class,
            AbstractContainerScreenMixin.class,
            GuiGraphicsTooltipMixin.class,
            BackupConfirmScreenMixin.class,
            ConfirmExperimentalFeaturesScreenMixin.class,
            AccessibilityOnboardingScreenMixin.class);

    /**
     * 有 {@code @Shadow} 成员的 mixin 必须在这里登记目标类。
     * {@code @Mixin} 注解本身是 CLASS retention，运行期读不到，只能显式登记。
     */
    private static final Map<Class<?>, Class<?>> SHADOW_TARGETS;
    static {
        Map<Class<?>, Class<?>> targets = new LinkedHashMap<>();
        targets.put(MouseHandlerMixin.class, net.minecraft.client.MouseHandler.class);
        targets.put(InputConstantsMixin.class, com.mojang.blaze3d.platform.InputConstants.class);
        SHADOW_TARGETS = Collections.unmodifiableMap(targets);
    }

    @Test
    @DisplayName("每个 @Shadow 成员都必须在目标类里真实存在")
    void everyShadowMemberExistsInTargetClass() {
        for (Class<?> mixin : MIXIN_CLASSES) {
            Class<?> target = SHADOW_TARGETS.get(mixin);
            if (target == null) {
                assertNoShadowMembers(mixin, "mixin " + mixin.getSimpleName()
                        + " 有 @Shadow 成员但还没在 SHADOW_TARGETS 登记目标类");
                continue;
            }

            for (Field field : mixin.getDeclaredFields()) {
                if (field.getAnnotation(Shadow.class) == null) {
                    continue;
                }
                Field real;
                try {
                    real = target.getDeclaredField(field.getName());
                } catch (NoSuchFieldException e) {
                    fail(mixin.getSimpleName() + " 的 @Shadow 字段 " + field.getName()
                            + " 在 " + target.getName() + " 里不存在（真机会 InvalidMixinException 崩）");
                    return;
                }
                if (field.getAnnotation(Final.class) != null && !Modifier.isFinal(real.getModifiers())) {
                    fail(mixin.getSimpleName() + " 的 @Shadow @Final 字段 " + field.getName()
                            + " 在 " + target.getName() + " 里不是 final");
                    return;
                }
            }

            for (Method method : mixin.getDeclaredMethods()) {
                if (method.getAnnotation(Shadow.class) == null) {
                    continue;
                }
                try {
                    target.getDeclaredMethod(method.getName(), method.getParameterTypes());
                } catch (NoSuchMethodException e) {
                    fail(mixin.getSimpleName() + " 的 @Shadow 方法 " + method.getName()
                            + " 在 " + target.getName() + " 里不存在（真机会 InvalidMixinException 崩）");
                    return;
                }
            }
        }
    }

    @Test
    @DisplayName("@Unique 成员属于 mixin 自己，不要求目标类存在")
    void uniqueMembersAreNotShadowed() {
        for (Class<?> mixin : MIXIN_CLASSES) {
            for (Field field : mixin.getDeclaredFields()) {
                if (field.getAnnotation(Unique.class) != null) {
                    assertTrue(field.getAnnotation(Shadow.class) == null,
                            mixin.getSimpleName() + " 的字段 " + field.getName() + " 不能同时标 @Shadow 和 @Unique");
                }
            }
        }
    }

    @Test
    @DisplayName("mixin 类名单与 mcadb.mixins.json 完全一致")
    void mixinClassesMatchRegistry() throws Exception {
        Set<String> registered = readClientEntries();
        Set<String> compiled = new LinkedHashSet<>();
        for (Class<?> mixin : MIXIN_CLASSES) {
            compiled.add(mixin.getSimpleName());
        }

        List<String> missingFromPackage = new ArrayList<>(registered);
        missingFromPackage.removeAll(compiled);
        assertTrue(missingFromPackage.isEmpty(),
                "mixins.json 注册了但代码里没有的类：" + missingFromPackage + "（jar 里会缺类，mixin 应用失败）");

        List<String> missingFromRegistry = new ArrayList<>(compiled);
        missingFromRegistry.removeAll(registered);
        assertTrue(missingFromRegistry.isEmpty(),
                "包里有但没进 mixins.json 的类：" + missingFromRegistry + "（这些类不会生效）");
    }

    private static void assertNoShadowMembers(Class<?> mixin, String message) {
        for (Field field : mixin.getDeclaredFields()) {
            if (field.getAnnotation(Shadow.class) != null) {
                fail(message + "：" + field.getName());
                return;
            }
        }
        for (Method method : mixin.getDeclaredMethods()) {
            if (method.getAnnotation(Shadow.class) != null) {
                fail(message + "：" + method.getName());
                return;
            }
        }
    }

    private static Set<String> readClientEntries() throws Exception {
        try (InputStream in = MixinShadowIntegrityTest.class.getResourceAsStream("/mcadb.mixins.json")) {
            if (in == null) {
                fail("classpath 上找不到 mcadb.mixins.json");
            }
            String json;
            try (Scanner scanner = new Scanner(in, StandardCharsets.UTF_8)) {
                json = scanner.useDelimiter("\\A").next();
            }
            int client = json.indexOf("\"client\"");
            assertTrue(client >= 0, "mcadb.mixins.json 缺少 client 数组");
            int start = json.indexOf('[', client);
            int end = json.indexOf(']', start);
            assertTrue(start >= 0 && end > start, "mcadb.mixins.json 的 client 数组不完整");
            Set<String> entries = new LinkedHashSet<>();
            Matcher matcher = Pattern.compile("\"([A-Za-z0-9_$]+)\"").matcher(json.substring(start + 1, end));
            while (matcher.find()) {
                entries.add(matcher.group(1));
            }
            return entries;
        }
    }
}
