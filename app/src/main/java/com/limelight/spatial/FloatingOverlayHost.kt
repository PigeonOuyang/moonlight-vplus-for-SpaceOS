package com.limelight.spatial

import android.view.View

/**
 * Hosts a window-sized overlay in front of the owning window's coplanar base plane
 * on SpaceOS. Android variants return no host and keep the original content-view path.
 */
interface FloatingOverlayHost {
    /**
     * Attaches [view] to the platform overlay window. Returns false when the caller
     * must keep adding the view to its original content parent.
     */
    fun attach(view: View): Boolean

    fun detach()
}
