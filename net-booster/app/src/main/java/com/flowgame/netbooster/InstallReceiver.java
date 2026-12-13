package com.flowgame.netbooster;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** رد أندرويد على طلب تثبيت التحديث. */
public class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Update.message = status == PackageInstaller.STATUS_FAILURE_CONFLICT
                    || (detail != null && detail.contains("UPDATE_INCOMPATIBLE"))
                    ? "التوقيع مختلف: احذف التطبيق ونزل النسخة الجديدة من الرابط"
                    : status == PackageInstaller.STATUS_FAILURE_ABORTED ? "اتلغى التثبيت" : "فشل التثبيت: " + detail;
            App.log(context, Update.message);
        }
    }
}
