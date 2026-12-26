package com.gg.SaltDiscordPlugin.discord;

import com.gg.SaltDiscordPlugin.Config;
import com.google.gson.JsonObject;
import de.jcm.discordgamesdk.Core;
import de.jcm.discordgamesdk.CreateParams;
import de.jcm.discordgamesdk.LogLevel;
import de.jcm.discordgamesdk.Result;
import de.jcm.discordgamesdk.activity.Activity;
import de.jcm.discordgamesdk.impl.Command;
import de.jcm.discordgamesdk.impl.commands.SetActivity;

import java.lang.reflect.Field;

/** 一个 Core 只对应一次 IPC 握手，所有 SDK 调用由连接线程串行执行。 */
final class DiscordSession implements DiscordRichPresence.Session {
    private final Core core;
    private Core.CorePrivate api;

    DiscordSession(long clientId) {
        try (CreateParams params = new CreateParams()) {
            params.setClientID(clientId);
            params.setFlags(CreateParams.Flags.NO_REQUIRE_DISCORD);
            core = new Core(params);
        }
        core.setLogHook(LogLevel.ERROR, (level, message) ->
                System.err.printf("[%s] %s%n", level, message));
    }

    @Override
    public boolean isReady() {
        // NO_REQUIRE_DISCORD 允许无通道的 Core 构造成功。收到 READY 后 SDK 才会填充用户。
        return core.isDiscordRunning() && core.userManager().getCurrentUser() != null;
    }

    @Override
    public void runCallbacks() {
        core.runCallbacks();
    }

    @Override
    public void send(Activity activity) {
        // SDK 的 Activity 模型缺少 status_display_type。保留自定义字段，让 SDK 分配 nonce 并管理回调。
        if (api == null) {
            try {
                Field field = Core.class.getDeclaredField("corePrivate");
                field.setAccessible(true);
                api = (Core.CorePrivate) field.get(core);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("无法获取 Discord SDK 内部接口", e);
            }
        }
        SetActivity.Args args = new SetActivity.Args(api.pid, activity);
        JsonObject json = api.getGson().toJsonTree(args).getAsJsonObject();
        int displayType = DisplayType.valueOf(Config.getInstance().getDisplayType()).ordinal();
        json.getAsJsonObject("activity").addProperty("status_display_type", displayType);
        api.sendCommand(Command.Type.SET_ACTIVITY, json, command -> {
            Result result = api.checkError(command);
            if (result != Result.OK) {
                System.err.println("更新 Discord 状态失败: " + result);
            }
        });
    }

    @Override
    public void close() {
        core.close();
    }
}
