package com.limelight.spatial;

import android.app.Activity;
import android.content.Context;
import android.view.WindowManager;
import com.pico.spatial.ui.foundation.window.SpatialWindowKt;
import com.pico.spatial.ui.foundation.window.SpatialWindowProperties;
import com.pico.spatial.ui.foundation.window.WindowSizeBehaviors;
import com.pico.spatial.ui.platform.LayerType;
import com.pico.spatial.ui.platform.Material;
import com.pico.spatial.ui.platform.SpatialWindowAnimationType;
import com.pico.spatial.ui.platform.SpatialWindowType;
import com.pico.spatial.ui.platform.WindowPriority;
import com.pico.spatial.ui.foundation.window.AugmentProperties;
import com.pico.spatial.ui.foundation.window.AugmentsKt;
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D;
import com.pico.spatial.ui.foundation.geometry.IntOffset3D;
import com.pico.spatial.ui.foundation.geometry.Rotation3D;
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D;
import com.pico.spatial.ui.platform.ViewPoint;
import java.util.EnumSet;

/** XML bridge to the same native attributes used by SDK 6.3.4 SpatialPopup.
 * Java can call the published JVM method without depending on Compose internals.
 */
public final class NativeSpatialWindows {
    private NativeSpatialWindows() {}

    private static final class AugmentConstructor {
        static final java.lang.reflect.Constructor<AugmentProperties> INSTANCE = create();
        private static java.lang.reflect.Constructor<AugmentProperties> create() {
            try {
                java.lang.reflect.Constructor<AugmentProperties> constructor =
                        AugmentProperties.class.getDeclaredConstructor(NormalizedPoint3D.class,
                                long.class, IntOffset3D.class, Rotation3D.class, java.util.Set.class);
                constructor.setAccessible(true);
                return constructor;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Unable to resolve SDK augment constructor", error);
            }
        }
    }

    /** Non-modal XML HUD. Free mode deliberately has no augment anchor or follow properties. */
    public static void applyPerformance(WindowManager.LayoutParams params, boolean attached, int x, int y) {
        applyPerformance(params, attached, x, y, 0);
    }

    public static void applyPerformance(WindowManager.LayoutParams params, boolean attached, int x, int y, int depth) {
        int originalType = params.type;
        AugmentProperties augment = null;
        if (attached) {
            try {
                augment = AugmentConstructor.INSTANCE.newInstance(new NormalizedPoint3D(0f, 0f, 0f),
                        AugmentsKt.AugmentContentAlignment(0f, 0f), new IntOffset3D(x, y, depth),
                        new Rotation3D(0f, RotationAxis3D.Companion.getZ(), new NormalizedPoint3D(0f, 0f, 0f)),
                        EnumSet.allOf(ViewPoint.class));
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Unable to create performance augment", error);
            }
        }
        SpatialWindowKt.applySpatialProperties(params, new SpatialWindowProperties(
                LayerType.None, SpatialWindowType.None, 0f,
                SpatialWindowAnimationType.None, Material.None, true, augment,
                WindowPriority.P1, false, false, false, WindowSizeBehaviors.Adaptive, true, true));
        params.type = originalType;
        params.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
        params.dimAmount = 0f;
    }

    /** A transparent drag receiver/screen HUD must not extend Game's collision or caption geometry. */
    public static void applyPerformanceCanvas(WindowManager.LayoutParams params, int x, int y, int depth) {
        applyPerformance(params, true, x, y, depth);
        configureFloatingAttachment(params, depth);
    }

    /**
     * A Game-local UI layer that overlaps the coplanar base plane must float slightly in
     * front of it. Keep the caller's Android flags, animations and dim amount unchanged.
     */
    public static void applyFloatingOverlay(WindowManager.LayoutParams params, int x, int y, int depth) {
        int flags = params.flags;
        int windowAnimations = params.windowAnimations;
        float dimAmount = params.dimAmount;
        applyPerformance(params, true, x, y, depth);
        params.flags = flags;
        params.windowAnimations = windowAnimations;
        params.dimAmount = dimAmount;
        configureFloatingAttachment(params, depth);
    }

    /**
     * Non-extension, decoupled view attachment with an explicit depth. It must not
     * extend Game's collision or Caption Bar geometry.
     */
    private static void configureFloatingAttachment(WindowManager.LayoutParams params, int depth) {
        try {
            Object attributes = spaceAttributes(params);
            Class<?> concrete = attributes.getClass();
            concrete.getMethod("setIsViewAttachment", boolean.class).invoke(attributes, true);
            concrete.getMethod("setIsViewAttachmentDecoupled", boolean.class).invoke(attributes, true);
            concrete.getMethod("setParentContainerId", int.class).invoke(attributes, 0);
            concrete.getMethod("setEnableVstColorBg", boolean.class).invoke(attributes, false);
            java.lang.reflect.Field extension = concrete.getDeclaredField("isExtensionWindow");
            extension.setAccessible(true);
            extension.setBoolean(attributes, false);
            concrete.getMethod("setPositionZ", float.class).invoke(attributes, (float) depth);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Unable to configure floating attachment", error);
        }
    }

    public static int performanceOwnerId(Activity owner) {
        try { return containerId(owner); }
        catch (ReflectiveOperationException | IllegalStateException error) { return -1; }
    }

    public static int placementContainerId(com.pico.spatial.ui.foundation.dsl.ContainerProxy proxy) {
        try {
            return (Integer) proxy.getClass().getMethod("getContainerId$foundation_release").invoke(proxy);
        } catch (ReflectiveOperationException error) { return -1; }
    }

    /** XML hosts need the same content boundary that Modifier.windowConstraints supplies. */
    public static boolean resizePerformanceWindow(Activity owner, int width, int height) {
        try {
            int id = containerId(owner);
            com.pico.spatial.core.container.SpatialContainerManager.setWindowContainerBoundary(
                    id, com.pico.spatial.core.container.Form.PLANAR,
                    width, width, height, height, 0, 0);
            com.pico.spatial.core.container.SpatialContainerManager.resizeWindowContainer(id, width, height);
            return true;
        } catch (ReflectiveOperationException | IllegalStateException error) {
            com.limelight.LimeLog.warning("Performance container is not ready: " + error.getMessage());
            return false;
        }
    }

    public static void apply(WindowManager.LayoutParams params, boolean menu, int depth) {
        int originalType = params.type;
        SpatialWindowKt.applySpatialProperties(params, new SpatialWindowProperties(
                depth > 1 ? LayerType.Level23 : depth > 0 ? LayerType.Level22 : LayerType.Level21,
                SpatialWindowType.None, 0f,
                menu ? SpatialWindowAnimationType.Menu : SpatialWindowAnimationType.AlertDialog,
                Material.None, false, null, WindowPriority.P1,
                true, true, false, WindowSizeBehaviors.Adaptive, false, true));
        // The SDK's default window type must not replace a prepared nested type
        // or change the immutable type of an already attached XML/Compose popup.
        params.type = originalType;
    }

    /** A decoration bound to the host, with neither a modal shade nor input ownership. */
    public static void applyBackdrop(WindowManager.LayoutParams params, int backOffset, Activity owner) {
        int originalType = params.type;
        try {
            // The alignment value class makes the public JVM constructor synthetic.
            // Reflect only that SDK constructor, using its published geometry types.
            java.lang.reflect.Constructor<AugmentProperties> constructor =
                    AugmentProperties.class.getDeclaredConstructor(NormalizedPoint3D.class,
                            long.class, IntOffset3D.class, Rotation3D.class, java.util.Set.class);
            constructor.setAccessible(true);
            AugmentProperties augment = constructor.newInstance(
                    new NormalizedPoint3D(0.5f, 0.5f, 0f),
                    AugmentsKt.AugmentContentAlignment(0.5f, 0.5f),
                    new IntOffset3D(0, 0, -backOffset),
                    new Rotation3D(0f, RotationAxis3D.Companion.getZ(), new NormalizedPoint3D(0.5f, 0.5f, 0f)),
                    EnumSet.allOf(ViewPoint.class));
            SpatialWindowKt.applySpatialProperties(params, new SpatialWindowProperties(
                    LayerType.None, SpatialWindowType.None, 0f,
                    SpatialWindowAnimationType.None, Material.None, true, augment,
                    WindowPriority.P1, false, false, false,
                    WindowSizeBehaviors.Adaptive, true, true));
            // A rear media child must stay below its owner's Android surface.
            // SDK P1 would otherwise replace it with a foreground popup type.
            params.type = originalType;
            params.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
            params.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
            params.dimAmount = 0f;
            // An expanded decoration must not enlarge its owner's container or
            // shift the system Caption Bar below the decorative bottom edge.
            Object attributes = spaceAttributes(params);
            Class<?> concrete = attributes.getClass();
            concrete.getMethod("setIsViewAttachment", boolean.class).invoke(attributes, true);
            concrete.getMethod("setIsViewAttachmentDecoupled", boolean.class).invoke(attributes, true);
            // TYPE_APPLICATION_MEDIA already follows the owner's window token.
            // PICO's computeParentContainerWindowIfNeeded resets x/y to zero
            // when parentContainerId > 0, preventing a larger rear child from
            // surrounding the client rectangle. Keep the Android parent only.
            concrete.getMethod("setParentContainerId", int.class).invoke(attributes, 0);
            concrete.getMethod("setEnableVstColorBg", boolean.class).invoke(attributes, false);
            // ArgumentBuilder marks every augment as an extension window.
            // A background is a view attachment: including its enlarged quad
            // in extension geometry moves the system control bar below it.
            java.lang.reflect.Field extension = concrete.getDeclaredField("isExtensionWindow");
            extension.setAccessible(true);
            extension.setBoolean(attributes, false);
            // Non-extension attachments use positionZ, not the augment offset.
            // Without an explicit value the platform inserts a +192px popup
            // depth, which puts the decoration in front of the owner.
            concrete.getMethod("setPositionZ", float.class).invoke(attributes, -(float) backOffset);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Unable to create SDK background augment", error);
        }
    }

    /** Disable the native VST color fill without changing main-window geometry or chrome. */
    public static void applyBrowseWindow(Activity owner) {
        try {
            WindowManager.LayoutParams params = owner.getWindow().getAttributes();
            Object attributes = spaceAttributes(params);
            attributes.getClass().getMethod("setEnableVstColorBg", boolean.class)
                    .invoke(attributes, false);
            owner.getWindow().setAttributes(params);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Unable to configure browse window transparency", error);
        }
    }

    private static Object spaceAttributes(WindowManager.LayoutParams params)
            throws ReflectiveOperationException {
        return Class.forName("android.view.SpaceWindowManager")
                .getMethod("getSpaceWindowAttributes", WindowManager.LayoutParams.class)
                .invoke(null, params);
    }

    private static int containerId(Activity owner) throws ReflectiveOperationException {
        Class<?> managerClass = Class.forName("com.spatial.app.SpatialContainerManager");
        Object manager = managerClass.getMethod("getInstance").invoke(null);
        Object container = managerClass.getMethod("getContainerByContext", Context.class).invoke(manager, owner);
        if (container == null) throw new IllegalStateException("Browse container is not ready");
        return (Integer) Class.forName("com.spatial.app.BaseAppContainer")
                .getMethod("getContainerId").invoke(container);
    }
}
