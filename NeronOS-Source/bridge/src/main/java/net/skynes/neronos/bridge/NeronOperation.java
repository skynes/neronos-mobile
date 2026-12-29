package net.skynes.neronos.bridge;

import android.os.Parcel;
import android.os.Parcelable;

/** A closed, typed operation request. It contains no package, UID, intent or settings key. */
public final class NeronOperation implements Parcelable {
    public static final int WIFI = 1;

    private final String requestId;
    private final int operation;
    private final boolean enable;
    private final int value;

    public NeronOperation(String requestId, int operation, boolean enable) {
        this(requestId, operation, enable, 0);
    }

    public NeronOperation(String requestId, int operation, boolean enable, int value) {
        this.requestId = requestId;
        this.operation = operation;
        this.enable = enable;
        this.value = value;
    }

    private NeronOperation(Parcel in) {
        requestId = in.readString();
        operation = in.readInt();
        enable = in.readInt() != 0;
        value = in.readInt();
    }

    public String requestId() { return requestId; }
    public int operation() { return operation; }
    public boolean enable() { return enable; }
    public int value() { return value; }

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeString(requestId);
        dest.writeInt(operation);
        dest.writeInt(enable ? 1 : 0);
        dest.writeInt(value);
    }

    public static final Creator<NeronOperation> CREATOR = new Creator<>() {
        @Override public NeronOperation createFromParcel(Parcel source) { return new NeronOperation(source); }
        @Override public NeronOperation[] newArray(int size) { return new NeronOperation[size]; }
    };
}
