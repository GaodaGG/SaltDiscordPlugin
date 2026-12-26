package com.gg.SaltDiscordPlugin;

import com.gg.SaltDiscordPlugin.discord.DiscordRichPresence;
import com.xuncorp.spw.workshop.api.WorkshopApi;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("unused")
public class ButtonClick {
    public static void onButtonClick() {
        String url = "https://github.com/GaodaGG/SaltDiscordPlugin/blob/master/CLOUDFLARE_R2_SETUP.md";
        openWebpage(url);
    }

    public static void reInitDiscord() {
        DiscordRichPresence.getInstance().shutdown();

        AtomicBoolean handled = new AtomicBoolean(false);
        DiscordRichPresence.getInstance().initialize(new DiscordRichPresence.InitializeCallback() {
            @Override
            public void onSuccess() {
                Utils.syncCurrentSongAsync();
                if (handled.compareAndSet(false, true)) {
                    WorkshopApi.ui().toast("已重新初始化Discord Rich Presence", WorkshopApi.Ui.ToastType.Success);
                }
            }

            @Override
            public void onFailure(String errorMessage) {
                WorkshopApi.ui().toast("重新初始化失败: " + errorMessage, WorkshopApi.Ui.ToastType.Error);
            }
        });
    }

    private static void openWebpage(String url) {
        try {
            ProcessBuilder pb = new ProcessBuilder("cmd", "/c", "start", url);
            Runtime.getRuntime().exec(pb.command().toArray(new String[0]));
        } catch (IOException e) {
            WorkshopApi.ui().toast("无法打开链接，请手动访问: " + url, WorkshopApi.Ui.ToastType.Error);
        }
    }
}
