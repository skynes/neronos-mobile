{
    private val neronAmbient = NeronAmbient(this)
    private var neronDrawing = false
    private var neronReplacedClock = false
    private var neronOwner = false
    private val neronUser = object : android.content.BroadcastReceiver() {
        override fun onReceive(source: Context, event: android.content.Intent) {
            neronOwner = event.getIntExtra(android.content.Intent.EXTRA_USER_HANDLE, -1) == 0
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.registerReceiver(neronUser, android.content.IntentFilter(android.content.Intent.ACTION_USER_SWITCHED), Context.RECEIVER_NOT_EXPORTED)
        neronOwner = android.app.ActivityManager.getCurrentUser() == 0
        neronAmbient.attach()
    }

    override fun onDetachedFromWindow() {
        neronAmbient.detach()
        context.unregisterReceiver(neronUser)
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        neronDrawing = neronOwner && neronAmbient.prepare()
        neronReplacedClock = false
        try {
            super.dispatchDraw(canvas)
            if (neronReplacedClock) neronAmbient.render(canvas)
        } finally {
            neronDrawing = false
        }
    }

    override fun drawChild(canvas: android.graphics.Canvas, child: android.view.View, drawingTime: Long): Boolean {
        if (neronDrawing && child.visibility == android.view.View.VISIBLE && child.alpha > 0f &&
                (child.id == com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE ||
                child.id == com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL)) {
            neronReplacedClock = true
            return false
        }
        return super.drawChild(canvas, child, drawingTime)
    }
}
