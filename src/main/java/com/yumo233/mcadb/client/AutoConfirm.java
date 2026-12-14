package com.yumo233.mcadb.client;

import com.yumo233.mcadb.config.ScaffoldConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * 无人值守客户端的「一次性拦截界面」自动按掉器。
 *
 * <p>目前接了两处，共用同一套机制、两个独立开关：
 * <ul>
 *   <li><b>实验性存档确认框</b>（{@code client.autoConfirmExperimentalWorld}，见
 *       {@code BackupConfirmScreenMixin}）：我们注册了 {@code worldbox:sandbox} 维度，存档
 *       {@code level.dat} 里 {@code WasModded=1}、{@code confirmedExperimentalSettings=0}，
 *       原版每次打开都弹「Worlds using Experimental Settings are not supported」。</li>
 *   <li><b>首次启动的辅助功能引导</b>（{@code client.autoDismissBlockingScreens}，见
 *       {@code AccessibilityOnboardingScreenMixin}）：{@code options.txt} 里没有
 *       {@code onboardAccessibility:false} 时出现，不点 Continue 就一直挡在主菜单之前。</li>
 * </ul>
 *
 * <p>做法：mixin 挂在目标界面的 {@code init} 尾巴上（按钮都建好了），按标题认人、按文案找按钮，
 * 然后推迟一帧按一次。等价于人手点一次——这些界面自己的按钮回调会顺手把「下次别再弹」的标记写回去，
 * 所以第二次启动就不会再出现。
 *
 * <p>三条硬要求写在 {@link #pressButtonOnce} 里：
 * <ul>
 *   <li><b>只点一次</b>：mixin 侧每个界面实例一个 {@code @Unique} 开关；这里再核对「当前界面还是不是它」。</li>
 *   <li><b>在渲染线程</b>：走 {@link Minecraft#execute(Runnable)}，游戏下一次 tick 在主线程执行。</li>
 *   <li><b>不抢焦点、不抖动</b>：推迟一帧 + 界面已被换掉就放弃，绝不强行 {@code setScreen}。</li>
 * </ul>
 */
public final class AutoConfirm {

    private AutoConfirm() {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("mc-adb");

    /** 日志锚点，便于在几百行日志里 grep。 */
    public static final String MARK = "MARK mcadb.auto_confirm";

    /** 实验性存档备份确认框：标题 /「我知道我在做什么」按钮。 */
    public static final String EXPERIMENTAL_TITLE = "selectWorld.backupQuestion.experimental";
    public static final String EXPERIMENTAL_SKIP_BACKUP_BUTTON = "selectWorld.backupJoinSkipButton";

    /** 首次启动的辅助功能引导：标题 /「继续」按钮。 */
    public static final String ONBOARDING_TITLE = "accessibility.onboarding.screen.title";
    public static final String ONBOARDING_CONTINUE_BUTTON = "gui.continue";

    /**
     * 实验性存档确认框（打开已有沙盘世界时弹出的那个）。
     *
     * @return true 表示「已经安排好按一次」
     */
    public static boolean experimentalWorldConfirm(Screen screen) {
        return pressButtonOnce(screen, EXPERIMENTAL_TITLE, EXPERIMENTAL_SKIP_BACKUP_BUTTON,
                "打开实验性/沙盘存档的备份确认框（按完会把 confirmedExperimentalSettings 写成 1）",
                "client.autoConfirmExperimentalWorld",
                ScaffoldConfig.snapshot().clientAutoConfirmExperimentalWorld());
    }

    /**
     * 首次启动的辅助功能引导（Welcome to Minecraft! / Narrator / Continue）。
     *
     * @return true 表示「已经安排好按一次」
     */
    public static boolean accessibilityOnboarding(Screen screen) {
        return pressButtonOnce(screen, ONBOARDING_TITLE, ONBOARDING_CONTINUE_BUTTON,
                "首次启动的辅助功能引导（按完会把 options.txt 的 onboardAccessibility 写成 false）",
                "client.autoDismissBlockingScreens",
                ScaffoldConfig.snapshot().clientAutoDismissBlockingScreens());
    }

    /**
     * 在 {@code screen} 里找标题/按钮文案匹配的那颗按钮，并推迟一帧按一次。
     *
     * @param screen     刚 init 完的界面
     * @param titleKey   该界面标题的翻译键；只有标题对得上才动手（避免误点别的确认框）
     * @param buttonKey  要按的那颗按钮的翻译键
     * @param why        人话说明，写进日志（含「按完会发生什么」）
     * @param switchName 控制它的配置项名，关掉时写进日志
     * @param enabled    开关当前值
     * @return true 表示「已经安排好按一次」
     */
    public static boolean pressButtonOnce(Screen screen, String titleKey, String buttonKey, String why,
                                          String switchName, boolean enabled) {
        if (screen == null) {
            return false;
        }
        if (!enabled) {
            LOGGER.info("[mcadb] 自动按掉已关闭（{}=false），{} 保持原样等人点。", switchName, why);
            return false;
        }
        String screenTitle = safeString(screen.getTitle());
        String wantTitle = safeString(Component.translatable(titleKey));
        if (!screenTitle.equals(wantTitle)) {
            return false;
        }
        AbstractButton button = findButton(screen, safeString(Component.translatable(buttonKey)));
        if (button == null) {
            LOGGER.warn("[mcadb] {} {}：界面标题对上了（{}）但没找到按钮 {}，保持原样。",
                    MARK, why, screenTitle, safeString(Component.translatable(buttonKey)));
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return false;
        }
        // 推迟一帧：init() 里同步按会把 setScreen 套进当前 init 里，容易半初始化；
        // 而且推迟之后玩家/流程自己换了界面，我们就可以直接放手（不抢焦点）。
        minecraft.execute(() -> {
            if (minecraft.screen != screen) {
                LOGGER.info("[mcadb] {} {}：界面已经换掉，放弃自动按（不抢焦点）。", MARK, why);
                return;
            }
            LOGGER.info("[mcadb] {} {}：自动按下「{}」，等价于人手点一次。",
                    MARK, why, safeString(button.getMessage()));
            button.onPress();
        });
        return true;
    }

    /** 按按钮文案找第一颗匹配的按钮。 */
    public static AbstractButton findButton(Screen screen, String label) {
        for (var child : screen.children()) {
            if (child instanceof AbstractButton button && label.equals(safeString(button.getMessage()))) {
                return button;
            }
        }
        return null;
    }

    private static String safeString(Component component) {
        if (component == null) {
            return "";
        }
        try {
            String s = component.getString();
            return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return "";
        }
    }
}
