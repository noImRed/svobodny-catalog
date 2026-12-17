package ru.svobodny.catalog.download;

import java.io.IOException;

/** Thrown when the user cancels a running APK download. */
public final class DownloadCancelledException extends IOException {
    public DownloadCancelledException() {
        super("Загрузка отменена пользователем");
    }
}
