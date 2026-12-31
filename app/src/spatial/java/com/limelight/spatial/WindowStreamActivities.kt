package com.limelight.spatial

import android.os.Bundle
import com.limelight.Game

/**
 * Window-stream slots. Each Activity has its own process/container in the
 * spatial manifest, so every stream keeps its own native connection state.
 * The shared lifecycle hookup lives in [WindowStreamSlots].
 */
class WindowStreamActivity1 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}

class WindowStreamActivity2 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}

class WindowStreamActivity3 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}

class WindowStreamActivity4 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}

class WindowStreamActivity5 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}

class WindowStreamActivity6 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}

class WindowStreamActivity7 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}

class WindowStreamActivity8 : Game() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WindowStreamSlots.prepareIntent(this)
        super.onCreate(savedInstanceState)
        WindowStreamSlots.attachActivity(this)
    }

    override fun onDestroy() {
        WindowStreamSlots.detachActivity(this)
        super.onDestroy()
    }
}
