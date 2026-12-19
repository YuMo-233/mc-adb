package com.yumo233.mcadb.client;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.api.ScaffoldFunction;
import com.yumo233.mcadb.api.Scope;

import java.util.List;
import java.util.Map;

/**
 * 注册 v1 的 10 个 {@code client.*} 内置函数（spec §8）。
 * <p>
 * 只在客户端调用（{@code FMLClientSetupEvent}）。每个函数的执行体都跑在
 * {@link ClientThread#callLong} 的流线程里，碰客户端状态时自己跳线程，
 * 所以 120 秒的进世界流程也不会卡住渲染线程或 HTTP 线程。
 */
public final class ClientFunctions {

    /** 截图等待渲染帧的超时（秒）。 */
    private static final int SCREENSHOT_TIMEOUT_SECONDS = 10;

    private ClientFunctions() {
    }

    /** 注册全部客户端函数；重复调用安全（已注册的会被跳过）。 */
    public static int registerAll() {
        int registered = 0;
        registered += register("client.screenshot", "截取当前游戏画面，返回 PNG 二进制（对应 adb exec-out screencap）",
                List.of(), args -> ScreenshotCapture.captureResult(SCREENSHOT_TIMEOUT_SECONDS));
        registered += register("client.ui", "导出当前界面的控件树（对应 adb uiautomator dump）",
                List.of(), args -> ScreenDump.dump());
        registered += register("client.screenState", "读取屏幕状态：尺寸、GUI 缩放、当前界面名、鼠标位置",
                List.of(), args -> ClientState.build().get("screen"));
        registered += register("client.tap", "点击屏幕坐标（GUI 缩放后的坐标；有界面点界面，无界面点世界）",
                List.of(Param.intParam("x"), Param.intParam("y")),
                args -> InputInjector.tap(intOf(args, "x"), intOf(args, "y")));
        registered += register("client.swipe", "从 (x1,y1) 拖动到 (x2,y2)，durationMs 毫秒",
                List.of(Param.intParam("x1"), Param.intParam("y1"), Param.intParam("x2"), Param.intParam("y2"),
                        Param.intParam("durationMs", 300)),
                args -> InputInjector.swipe(intOf(args, "x1"), intOf(args, "y1"), intOf(args, "x2"), intOf(args, "y2"),
                        intOf(args, "durationMs")));
        registered += register("client.key", "按一个键：KEYCODE_E / E / ESC / ENTER 等（GLFW 键码表）",
                List.of(Param.stringParam("key")),
                args -> InputInjector.key((String) args.get("key")));
        registered += register("client.text", "输入文本；没有界面时先按 T 打开聊天栏",
                List.of(Param.stringParam("text")),
                args -> InputInjector.text((String) args.get("text")));
        registered += register("client.cursor", "读取光标状态：GUI 坐标 x/y（窗口像素 ÷ GUI 缩放）、指针是否被游戏锁定 grabbed、当前是否 AI 接管 ai",
                List.of(), args -> CursorControl.snapshot());
        registered += register("client.move", "把光标移到 GUI 坐标 (x,y)，只移动不点击（悬停验证用）",
                List.of(Param.intParam("x"), Param.intParam("y")),
                args -> CursorControl.move(intOf(args, "x"), intOf(args, "y")));
        registered += register("client.enterWorld", "进入一个已有存档（按名字不区分大小写模糊匹配）",
                List.of(Param.stringParam("world")),
                args -> ClientGameFlow.enterWorld((String) args.get("world")));
        registered += register("client.createWorld", "创建并进入一个新世界",
                List.of(Param.stringParam("name", "scaffold"),
                        Param.stringParam("seed", ""),
                        Param.stringParam("gamemode", "creative"),
                        Param.stringParam("worldType", "normal")),
                args -> ClientGameFlow.createWorld((String) args.get("name"), (String) args.get("seed"),
                        (String) args.get("gamemode"), (String) args.get("worldType")));
        registered += register("client.leaveWorld", "退出当前世界，回到标题界面",
                List.of(), args -> ClientGameFlow.leaveWorld());
        registered += register("client.control", "读取/切换控制权：state=ai|human 省略则只读当前状态",
                List.of(Param.stringParam("state", "")),
                args -> {
                    Object requested = args.get("state");
                    AiControl.set(requested == null ? null : String.valueOf(requested));
                    java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
                    out.put("ok", true);
                    out.putAll(AiControl.snapshot());
                    return out;
                });
        registered += register("client.screenRecord", "录屏：按 fps 采样截图落盘到 run/mcadb-frames-<ts>/，写 manifest.json（fps≤10，时长≤30s）",
                List.of(Param.intParam("fps", 5), Param.intParam("seconds", 10), Param.stringParam("outputDir", "")),
                args -> ScreenRecorder.record(intOf(args, "fps"), intOf(args, "seconds"), (String) args.get("outputDir")));
        registered += register("client.command", "直通执行一条指令：客户端指令优先，否则交给服务端（对应 spec §4.4）",
                List.of(Param.stringParam("command")),
                args -> ClientCommands.run(String.valueOf(args.get("command"))));
        return registered;
    }

    private static int register(String name, String description, List<Param> params, ScaffoldFunction function) {
        if (ScaffoldApi.get(name) != null) {
            return 0;
        }
        ScaffoldApi.registerBuiltin(name, description, params, function, Scope.CLIENT);
        return 1;
    }

    private static int intOf(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value instanceof Number number ? number.intValue() : 0;
    }
}
