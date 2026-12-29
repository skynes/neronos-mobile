package net.skynes.neronos.bridge;

import android.app.PendingIntent;
import android.os.Parcel;
import android.os.Parcelable;

/** Typed, non-secret result for one operation request. */
public final class NeronResult implements Parcelable {
    private final String requestId;
    private final int operation;
    private final int status;
    private final int observedFlags;
    private final int observedValue;
    private final long expiresAtElapsed;
    private final int detail;
    private final PendingIntent confirmation;

    public NeronResult(String requestId, int operation, int status, int observedFlags,
                       int observedValue, long expiresAtElapsed, int detail, PendingIntent confirmation) {
        this.requestId = requestId;
        this.operation = operation;
        this.status = status;
        this.observedFlags = observedFlags;
        this.observedValue = observedValue;
        this.expiresAtElapsed = expiresAtElapsed;
        this.detail = detail;
        this.confirmation = confirmation;
    }

    private NeronResult(Parcel in) {
        requestId = in.readString();
        operation = in.readInt();
        status = in.readInt();
        observedFlags = in.readInt();
        observedValue = in.readInt();
        expiresAtElapsed = in.readLong();
        detail = in.readInt();
        confirmation = in.readTypedObject(PendingIntent.CREATOR);
    }

    public String requestId() { return requestId; }
    public int operation() { return operation; }
    public int status() { return status; }
    public int observedFlags() { return observedFlags; }
    public int observedValue() { return observedValue; }
    public long expiresAtElapsed() { return expiresAtElapsed; }
    public int detail() { return detail; }
    public PendingIntent confirmation() { return confirmation; }

    @Override public int describeContents() { return confirmation == null ? 0 : confirmation.describeContents(); }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeString(requestId);
        dest.writeInt(operation);
        dest.writeInt(status);
        dest.writeInt(observedFlags);
        dest.writeInt(observedValue);
        dest.writeLong(expiresAtElapsed);
        dest.writeInt(detail);
        dest.writeTypedObject(confirmation, flags);
    }

    public static final Creator<NeronResult> CREATOR = new Creator<>() {
        @Override public NeronResult createFromParcel(Parcel source) { return new NeronResult(source); }
        @Override public NeronResult[] newArray(int size) { return new NeronResult[size]; }
    };
}
