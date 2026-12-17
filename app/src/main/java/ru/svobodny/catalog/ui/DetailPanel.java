package ru.svobodny.catalog.ui;

import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** The interactive widgets of the app-details screen, updated by the install flow. */
public final class DetailPanel {
    public final Button installButton;
    /** The install button's label as rendered with the card (update or install); null without a button. */
    public final String installLabel;
    public final LinearLayout progressPanel;
    public final ProgressBar progressBar;
    public final TextView progressText;
    public final Button cancelButton;
    /** Present only while the app is installed; hands the package to the system uninstaller. */
    public final Button deleteButton;

    DetailPanel(Button installButton, String installLabel, LinearLayout progressPanel,
                ProgressBar progressBar, TextView progressText, Button cancelButton,
                Button deleteButton) {
        this.installButton = installButton;
        this.installLabel = installLabel;
        this.progressPanel = progressPanel;
        this.progressBar = progressBar;
        this.progressText = progressText;
        this.cancelButton = cancelButton;
        this.deleteButton = deleteButton;
    }

    public void showProgressPanel() {
        if (progressPanel != null) progressPanel.setVisibility(View.VISIBLE);
    }

    public void hideProgressPanel() {
        if (progressPanel != null) progressPanel.setVisibility(View.GONE);
    }

    /** Cancellation only makes sense while a transfer is running. */
    public void showCancelButton() {
        if (cancelButton != null) cancelButton.setVisibility(View.VISIBLE);
    }

    public void hideCancelButton() {
        if (cancelButton != null) cancelButton.setVisibility(View.GONE);
    }

    /** Returns the install button to the label of its card state after a cancelled or failed download. */
    public void restoreInstallLabel(String fallback) {
        if (installButton != null) installButton.setText(installLabel == null ? fallback : installLabel);
    }
}
