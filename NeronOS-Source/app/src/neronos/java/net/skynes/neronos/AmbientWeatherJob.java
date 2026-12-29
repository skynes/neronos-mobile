package net.skynes.neronos;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PersistableBundle;
import android.provider.Settings;
import android.widget.EditText;
import com.f2p.neron.R;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

public final class AmbientWeatherJob extends JobService {
    private static final int PERIODIC = 0x4e415744;
    private static final int FIRST = PERIODIC + 1;
    private static final String CITY = "city";
    private final java.util.Map<Integer, JobParameters> running = new java.util.HashMap<>();

    static void settings(Activity owner) {
        EditText city = new EditText(owner);
        city.setSingleLine();
        city.setHint(R.string.ambient_city);
        city.setText(currentCity(owner));
        AlertDialog dialog = new AlertDialog.Builder(owner).setTitle(R.string.ambient_title)
                .setMessage(R.string.ambient_info).setView(city)
                .setNeutralButton(R.string.ambient_system, (window, button) ->
                        owner.startActivity(new Intent(Settings.ACTION_DISPLAY_SETTINGS)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ambient_save, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String input = city.getText().toString().strip();
            if (schedule(owner, input)) dialog.dismiss();
            else city.setError(owner.getString(R.string.ambient_error));
        });
    }

    private static String currentCity(Context context) {
        JobInfo job = context.getSystemService(JobScheduler.class).getPendingJob(PERIODIC);
        return job == null ? "" : job.getExtras().getString(CITY, "");
    }

    private static boolean schedule(Context context, String city) {
        if (!city.isEmpty() && !city.matches("[\\p{L}][\\p{L} .,'-]{1,63}")) return false;
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (city.isEmpty()) {
            jobs.cancel(PERIODIC);
            jobs.cancel(FIRST);
        } else {
            PersistableBundle data = new PersistableBundle();
            data.putString(CITY, city);
            ComponentName component = new ComponentName(context, AmbientWeatherJob.class);
            if (jobs.schedule(new JobInfo.Builder(PERIODIC, component).setPersisted(true).setPeriodic(3600000)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setExtras(data).build()) != JobScheduler.RESULT_SUCCESS) return false;
            jobs.schedule(new JobInfo.Builder(FIRST, component).setExtras(data)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
        }
        AmbientEvents.weather(context, 0, 0);
        return true;
    }

    @Override public boolean onStartJob(JobParameters job) {
        String city = job.getExtras().getString(CITY, "");
        if (city.isEmpty() || !city.equals(currentCity(this))) return false;
        running.put(job.getJobId(), job);
        new Thread(() -> {
            try {
                JSONObject place = fetch("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + Uri.encode(city))
                        .getJSONArray("results").getJSONObject(0);
                double latitude = place.getDouble("latitude"), longitude = place.getDouble("longitude");
                if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180) || !city.equals(currentCity(this))) return;
                JSONObject reading = fetch("https://api.open-meteo.com/v1/forecast?current=temperature_2m&timeformat=unixtime&latitude="
                        + latitude + "&longitude=" + longitude).getJSONObject("current");
                long time = Math.multiplyExact(reading.getLong("time"), 1000L);
                double degrees = reading.getDouble("temperature_2m");
                if (!(degrees >= -90 && degrees <= 65)) return;
                getMainExecutor().execute(() -> {
                    if (running.get(job.getJobId()) == job && city.equals(currentCity(this))) {
                        AmbientEvents.weather(this, time, (int) Math.round(degrees));
                    }
                });
            } catch (IOException | org.json.JSONException | RuntimeException unavailable) {
                return;
            } finally {
                getMainExecutor().execute(() -> {
                    if (running.remove(job.getJobId(), job)) jobFinished(job, false);
                });
            }
        }, "ambient-weather").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters job) {
        running.remove(job.getJobId());
        return false;
    }

    private static JSONObject fetch(String url) throws IOException, org.json.JSONException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(6000);
        try {
            if (connection.getResponseCode() != 200) throw new IOException();
            try (var input = connection.getInputStream()) {
                byte[] body = input.readNBytes(32769);
                if (body.length > 32768) throw new IOException();
                return new JSONObject(new String(body, StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }
}
