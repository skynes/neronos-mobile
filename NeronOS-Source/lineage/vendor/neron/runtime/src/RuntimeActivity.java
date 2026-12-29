package net.skynes.neronos.runtime;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local, interactive diagnostics only. Input extras, paths and launch intents carry no authority. */
public final class RuntimeActivity extends Activity {
    private static final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean active;
    private volatile int generation;
    private TextView summary, status;
    private Button boot, stack;
    private static final int BOOT = 11, STACK = 12;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48,120,48,48);
        summary = new TextView(this);
        summary.setTextSize(18);
        layout.addView(summary);
        status = new TextView(this);
        status.setTextSize(18);
        layout.addView(status);
        boot = action(layout, "Проверить загрузку Linux без сети", BOOT);
        stack = action(layout, "Проверить пакет Lampa ARM64", STACK);
        identityAction(layout,false);
        identityAction(layout,true);
        var scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
    }

    private void showProbe(AvfBoot.Probe probe) {
        String profiles = switch (probe) {
            case UNAVAILABLE -> "Нет доступа к AVF или не прошла проверка изоляции Linux.";
            case BOOT_ONLY -> "Доступна только проверка Linux. Профиль Lampa или вход консоли недоступен.";
            case BOTH -> "Проверены настройки Linux и Lampa: 1 процессор, без сети, дисков и общих папок.";
        };
        summary.setText("Neron Runtime · dev12\n\n" + profiles + " Проверка настроек не запускает VM."
                + (MediaService.provisioned()
                    ? "\n\nКлюч сервера задан. Для запуска нужно подтверждение владельца."
                    : "\n\nЗапуск агентом отключён: в сборке нет ключа сервера.")
                + "\n\nПроверка пакета не запускает контейнеры.");
    }

    private void identityAction(LinearLayout layout, boolean revoke) {
        Button button = new Button(this);
        button.setText(revoke ? "Отозвать ключ брокера" : "Настроить ключ брокера");
        button.setFilterTouchesWhenObscured(true);
        button.setOnClickListener(v -> {
            if (!active || busy.get() || !AvfBoot.permitted(this)) {
                status.setText("Нужны разблокированное устройство владельца и права AVF.");
                return;
            }
            var dialog = new AlertDialog.Builder(this).setTitle(button.getText())
                    .setMessage(revoke ? "Отозвать доступ гостя и удалить ключ с этого устройства?"
                        : "Создать или проверить аппаратный ключ этого устройства? Это не разрешает запуск приложений агентом.")
                    .setNegativeButton(android.R.string.cancel,null)
                    .setPositiveButton(android.R.string.ok,(d,i)->changeIdentity(revoke)).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        });
        layout.addView(button);
    }

    private void changeIdentity(boolean revoke) {
        if (!active || !AvfBoot.permitted(this) || !busy.compareAndSet(false,true)) return;
        int start = generation;
        new Thread(()-> {
            String result;
            try {
                if (!active || generation != start || !AvfBoot.permitted(this)) throw new SecurityException();
                if (revoke) BrokerIdentity.revoke(); else BrokerIdentity.enroll();
                result = revoke ? "Ключ отозван." : "Аппаратный ключ готов. Доступ агента ещё не предоставлен.";
            } catch (Exception | LinkageError failed) {
                result = "Ошибка ключа: " + failed.getClass().getSimpleName();
            } finally { busy.set(false); }
            final String message = result;
            runOnUiThread(()-> { if (!isDestroyed()) status.setText(message); });
        },"broker-identity").start();
    }

    private Button action(LinearLayout layout, String label, int code) {
        Button button = new Button(this);
        button.setText(label);
        button.setFilterTouchesWhenObscured(true);
        button.setOnClickListener(v -> {
            if (busy.get() || !active) return;
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),code);
        });
        layout.addView(button);
        return button;
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        var probe = AvfBoot.probe(this);
        boot.setEnabled(probe != AvfBoot.Probe.UNAVAILABLE);
        showProbe(probe);
        stack.setEnabled(getSystemService(android.os.UserManager.class).isSystemUser());
    }
    @Override protected void onPause() { active = false; generation++; super.onPause(); }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code,result,data);
        if (result != RESULT_OK || (code != BOOT && code != STACK)) return;
        Uri uri = data == null ? null : data.getData();
        if (uri == null || !"content".equals(uri.getScheme()) ||
                !("com.android.externalstorage.documents".equals(uri.getAuthority()) ||
                  "com.android.providers.downloads.documents".equals(uri.getAuthority()))) {
            status.setText("Выберите файл из локальных загрузок устройства.");
            return;
        }
        boolean linux = code == BOOT;
        AlertDialog prompt = new AlertDialog.Builder(this).setTitle(linux ? "Проверка AVF" : "Проверка Lampa")
                .setMessage(linux ? "Запустить проверочный Linux на 512 МиБ без сети и диска? Не покидайте этот экран."
                    : "Сверить размер и SHA-256 локальной копии? Контейнеры не запускаются.")
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok,(d,i)->check(uri,linux)).show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void check(Uri uri, boolean linux) {
        if (!active || !getSystemService(android.os.UserManager.class).isSystemUser() || !busy.compareAndSet(false,true)) return;
        status.setText("Проверка файла…");
        int start = generation;
        new Thread(() -> {
            String result;
            Path dir = getNoBackupFilesDir().toPath();
            try {
                clean(dir);
                if (dir.toFile().getUsableSpace() < (linux ? RuntimeInputs.BOOT_SIZE : RuntimeInputs.STACK_SIZE) + (1L << 30))
                    throw new IOException("space");
                try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri,"r")) {
                    if (fd == null || fd.getStatSize() != (linux ? RuntimeInputs.BOOT_SIZE : RuntimeInputs.STACK_SIZE))
                        throw new IOException("size");
                    try (var input = new ParcelFileDescriptor.AutoCloseInputStream(fd)) { RuntimeInputs.copy(input,dir,linux); }
                }
                if (linux) AvfBoot.run(this,dir,()->active && generation == start);
                result = linux ? "Получена метка PID 1. VM остановлена и удалена. Docker не проверялся."
                               : "Пакет Lampa совпадает с эталоном. Импорт и запуск не выполнялись.";
            } catch (Exception | LinkageError failed) {
                result = "Проверка не пройдена: " + (failed.getCause()==null ? failed : failed.getCause()).getClass().getSimpleName();
            } finally {
                try { clean(dir); } catch (IOException e) { result = "Cleanup failed"; }
                busy.set(false);
            }
            final String message = result;
            runOnUiThread(()-> { if (!isDestroyed()) status.setText(message); });
        },"runtime-check").start();
    }

    private static void clean(Path dir) throws IOException {
        for (String name : new String[]{"kernel","initrd","stack.tar"}) Files.deleteIfExists(dir.resolve(name));
    }
}
