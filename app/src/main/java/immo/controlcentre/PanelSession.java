package immo.controlcentre;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class PanelSession implements ViewTreeObserver.OnPreDrawListener {
    static final class Api {
        private static final String QS = "com.oplus.systemui.plugins.qs.";
        private static final String CUSTOM = QS + "customize.";
        final Class<?> controller, tileViewModel, addIntent;
        final Field root, stub, tilePanel, personal, other, indicator, personalComponent, otherComponent;
        final Field mountLeft, mountRight, mountTop;
        final Constructor<?> mountLayout;
        final Field viewModel, editing, adding, disabled, tracking, closing;
        final Method fullyExpanded;
        final Method normalState, personalTiles, otherTiles, data, spec, tile, sendIntent, addedTile, catalogSpec;
        final Object tileMapper;
        final Method specialMode, flowValue;
        final Object specialModeProvider;
        final Constructor<?> removeIntent;
        final Object targetPersonal, targetOther;
        final NativeTile.Api tileApi;
        final NativeWidgets.Api widgets;
        final ResizeSpring.Api resize;
        final PanelAnimation animation;
        final NativeReflow reflow;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            controller = loader.loadClass(QS + "OplusQSRootViewComponent");
            root = ControlCentreModule.field(controller.getSuperclass(), "mView");
            stub = ControlCentreModule.field(controller, "stub");
            tilePanel = ControlCentreModule.field(controller, "panelContainer");
            Class<?> mountParams = loader.loadClass("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams");
            mountLayout = mountParams.getConstructor(int.class, int.class);
            mountLeft = mountParams.getField("leftToLeft");
            mountRight = mountParams.getField("rightToRight");
            mountTop = mountParams.getField("topToTop");
            personal = ControlCentreModule.field(controller, "personalContainerView");
            other = ControlCentreModule.field(controller, "otherTilesContainerView");
            indicator = ControlCentreModule.field(controller, "pageIndicatorParent");
            personalComponent = ControlCentreModule.field(controller, "qsPersonalComponent");
            otherComponent = ControlCentreModule.field(controller, "qsOtherTilesComponent");
            viewModel = ControlCentreModule.field(personalComponent.getType(), "editViewModel");
            editing = ControlCentreModule.field(controller, "isEditMode");
            adding = ControlCentreModule.field(controller, "isAddingMode");
            disabled = ControlCentreModule.field(controller, "qsDisabled");
            tracking = ControlCentreModule.field(controller, "isTracking");
            closing = ControlCentreModule.field(controller, "isClosing");
            fullyExpanded = controller.getMethod("isFullyExpanded");
            normalState = viewModel.getType().getDeclaredMethod("getNormalState");
            personalTiles = normalState.getReturnType().getDeclaredMethod("getAllPersonalTiles");
            otherTiles = normalState.getReturnType().getDeclaredMethod("getOtherAddedTiles");

            Class<?> grid = loader.loadClass("com.oplusos.systemui.common.viewholder.GridData");
            data = grid.getDeclaredMethod("getData");
            tileViewModel = loader.loadClass(CUSTOM + "view.viewholder.TileViewModel");
            spec = tileViewModel.getDeclaredMethod("getSpec");
            tile = tileViewModel.getDeclaredMethod("getQsTile");
            Class<?> target = loader.loadClass(CUSTOM + "viewmodel.IntentTarget");
            Class<?> intent = loader.loadClass(CUSTOM + "viewmodel.TileEditIntent");
            addIntent = loader.loadClass(intent.getName() + "$AddOneTileIntent");
            addedTile = addIntent.getMethod("getGridTileInfo");
            Class<?> mapper = loader.loadClass(CUSTOM + "viewmodel.TileDataViewModelMapper");
            tileMapper = mapper.getField("Companion").get(null);
            catalogSpec = tileMapper.getClass().getMethod("getSpecFromGridData", grid);
            removeIntent = loader.loadClass(intent.getName() + "$RemoveOneTileIntent")
                    .getDeclaredConstructor(grid);
            sendIntent = viewModel.getType().getDeclaredMethod("sendIntent", intent, target);
            targetPersonal = target.getField("PERSONAL_LIST").get(null);
            targetOther = target.getField("OTHER_LIST").get(null);

            Class<?> special = loader.loadClass(QS + "OplusQSSpecialModeProvider");
            Object companion = special.getField("Companion").get(null);
            specialModeProvider = companion.getClass().getMethod("getInstance").invoke(companion);
            specialMode = special.getMethod("getSuperPowerSaveMode");
            flowValue = specialMode.getReturnType().getMethod("getValue");
            tileApi = new NativeTile.Api(loader);
            widgets = new NativeWidgets.Api(loader, viewModel.getType(), stub.getType());
            resize = new ResizeSpring.Api(loader);
            animation = new PanelAnimation(loader, controller, personalComponent.getType(), otherComponent.getType());
            reflow = new NativeReflow(loader, personalComponent.getType());
        }
    }

    private record Entry(TileSource source, Object data, Object target) {}

    private final Api api;
    private final Object controller, model, stub, personalMotion, otherMotion;
    private final FrameLayout root;
    private final ViewGroup tilePanel;
    private final View personal, other, indicator;
    private final TileGrid.Scroller scroll;
    private final TileGrid grid;
    private final NativeWidgets.SliderPair sliderPair;
    private final GridPreferences preferences;
    private final SharedPreferences settings;
    private final KeyguardManager keyguard;
    private final Rect box = new Rect();
    private final ViewTreeObserver observer;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener;
    private final ViewGroup.MarginLayoutParams mountParams;
    private final int swipeOverflowTag;
    private Map<String, Entry> entries = Map.of();
    private Object lastState;
    private boolean unsupported;
    private boolean active;
    private boolean closed;
    private boolean enabled;
    private boolean animationBound;
    private boolean swipeBound;
    private boolean verticalActive;
    private final List<PanelAnimation.RowPose> nativeRows = new ArrayList<>();
    private int normalTop;
    private int originalPersonalAccessibility, originalOtherAccessibility;
    private int personalVisibility, otherVisibility, indicatorVisibility;
    private boolean originalClipChildren;

    PanelSession(Api api, Object controller, FrameLayout root, SharedPreferences settings)
            throws ReflectiveOperationException {
        this.api = api;
        this.controller = controller;
        this.root = root;
        stub = api.stub.get(controller);
        Object personalController = api.personalComponent.get(controller);
        personalMotion = api.animation.personalDelegate.get(personalController);
        otherMotion = api.animation.otherDelegate.get(api.otherComponent.get(controller));
        tilePanel = (ViewGroup) api.tilePanel.get(controller);
        personal = (View) api.personal.get(controller);
        other = (View) api.other.get(controller);
        swipeOverflowTag = other.getResources().getIdentifier(PanelAnimation.SWIPE_OVERFLOW_TAG,
                "id", "com.android.systemui");
        indicator = (View) api.indicator.get(controller);
        model = api.viewModel.get(personalController);
        Context context = root.getContext();
        sliderPair = NativeWidgets.SliderPair.create(api.widgets, other.getContext(), model);
        keyguard = context.getSystemService(KeyguardManager.class);
        Context storage = context.createDeviceProtectedStorageContext();
        this.settings = settings;
        preferences = new GridPreferences(storage.getSharedPreferences(
                "immo.controlcentre.systemui", Context.MODE_PRIVATE));
        grid = new TileGrid(context, preferences, this::remove, api.resize, api.reflow,
                api.reflow.animator(personalController));
        scroll = new TileGrid.Scroller(context);
        scroll.setId(View.generateViewId());
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        mountParams = (ViewGroup.MarginLayoutParams) api.mountLayout.newInstance(0, 0);
        api.mountLeft.setInt(mountParams, 0);
        api.mountRight.setInt(mountParams, 0);
        api.mountTop.setInt(mountParams, 0);
        settingsListener = (preferences, key) -> {
            if (key == null || PanelSettings.ENABLED.equals(key)) root.post(this::loadSetting);
        };
        settings.registerOnSharedPreferenceChangeListener(settingsListener);
        observer = root.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        loadSetting();
    }

    private String lastReason = "";
    private void why(String reason) {
        if (!reason.equals(lastReason)) {
            lastReason = reason;
            Log.i(ControlCentreModule.TAG, "[dbg] state: " + reason);
        }
    }

    private void loadSetting() {
        if (closed) return;
        try {
            enabled = settings.getBoolean(PanelSettings.ENABLED, false);
            Log.i(ControlCentreModule.TAG, "[dbg] loadSetting enabled=" + enabled);
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to read the grid setting", error);
        }
        if (!enabled) deactivate();
        root.invalidate();
    }

    @Override public boolean onPreDraw() {
        if (closed) return true;
        try {
            boolean eligible = enabled && !keyguard.isDeviceLocked()
                    && root.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT
                    && !api.disabled.getBoolean(controller)
                    && !Boolean.TRUE.equals(api.flowValue.invoke(api.specialMode.invoke(api.specialModeProvider)));
            if (!eligible) {
                why("not eligible: enabled=" + enabled + " locked=" + keyguard.isDeviceLocked()
                        + " orientation=" + root.getResources().getConfiguration().orientation
                        + " qsDisabled=" + api.disabled.getBoolean(controller)
                        + " superPowerSave=" + api.flowValue.invoke(api.specialMode.invoke(api.specialModeProvider)));
                deactivate();
                return true;
            }
            Object state = api.normalState.invoke(model);
            if (state != lastState) {
                readTiles(state);
                lastState = state;
            }
            if (unsupported || !grid.hasTiles() || (sliderPair != null && sliderPair.failed())) {
                why("tiles problem: unsupported=" + unsupported + " hasTiles=" + grid.hasTiles()
                        + " sliderFailed=" + (sliderPair != null && sliderPair.failed())
                        + " entries=" + entries.size());
                deactivate();
                return true;
            }

            boolean editing = api.editing.getBoolean(controller);
            boolean adding = api.adding.getBoolean(controller);
            boolean resting = (boolean) api.fullyExpanded.invoke(controller)
                    && !api.tracking.getBoolean(controller) && !api.closing.getBoolean(controller);
            boolean horizontalSwipe = swipeOverflowTag != 0 && Boolean.TRUE.equals(other.getTag(swipeOverflowTag));
            scroll.setHorizontalSwipe(horizontalSwipe);
            int panelTop = topWithinRoot(tilePanel);
            int top = Math.min(topWithinRoot(personal), topWithinRoot(other)) - panelTop;
            if (resting && !editing && top > 0) normalTop = top;
            if (normalTop > 0) top = normalTop;
            int bottom = Math.min(tilePanel.getHeight() - tilePanel.getPaddingBottom(),
                    root.getHeight() - panelTop - dp(28));
            if (top < 0 || bottom - top < dp(80)) {
                why("geometry: top=" + top + " bottom=" + bottom + " panelTop=" + panelTop
                        + " rootH=" + root.getHeight() + " panelH=" + tilePanel.getHeight());
                if (!horizontalSwipe) deactivate();
                return true;
            }
            int width = Math.min(root.getWidth() - 2 * dp(32),
                    tilePanel.getWidth() - tilePanel.getPaddingLeft() - tilePanel.getPaddingRight());
            if (width <= 0) { why("width<=0"); return true; }
            int topMargin = Math.max(0, top - tilePanel.getPaddingTop());
            if (mountParams.topMargin != topMargin || mountParams.height != bottom - top
                    || mountParams.width != width) {
                mountParams.topMargin = topMargin;
                mountParams.height = bottom - top;
                mountParams.width = width;
                if (active) scroll.setLayoutParams(mountParams);
            }
            scroll.setCatalogOpen(adding);
            grid.setEditing(editing && !adding);
            why("eligible -> activate (tiles=" + entries.size() + ")");
            activate();
            grid.setListening(root.isShown() && tilePanel.isShown());
            if (root.isShown()) mirrorVerticalRows(editing, resting);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(ControlCentreModule.TAG, "Switching back to the stock panel", error);
            close();
        }
        return true;
    }

    private int topWithinRoot(View view) {
        box.set(0, 0, view.getWidth(), view.getHeight());
        root.offsetDescendantRectToMyCoords(view, box);
        return box.top;
    }

    private int dp(int value) {
        return Math.round(root.getResources().getDisplayMetrics().density * value);
    }

    boolean hasSwipeTargets(Object owner) {
        return owner == controller && active && enabled;
    }

    boolean wantsGridScroll(Object owner, MotionEvent event) {
        return active && (owner == root || owner instanceof ViewGroup parent && isUnder(parent))
                && scroll.wantsVerticalMove(event);
    }

    private boolean isUnder(ViewGroup ancestor) {
        for (var parent = root.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == ancestor) return true;
        }
        return false;
    }

    PanelAnimation.SwipeTargets horizontalTargets() {
        PanelAnimation.SwipeTargets targets = grid.horizontalTargets(
                scroll.getScrollY(), scroll.getHeight(), id -> {
                    Entry entry = entries.get(id);
                    return entry != null && entry.target() == api.targetOther;
                });
        if (!swipeBound && !targets.all().isEmpty()) {
            swipeBound = true;
            Log.i(ControlCentreModule.TAG, "Native horizontal swipe bound to " + targets.all().size()
                    + " tiles with " + targets.trailing().size() + " lower edge targets");
        }
        return targets;
    }

    boolean isStockTile(View view) {
        if (view == personal || view == other) return true;
        for (android.view.ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == personal || parent == other) return true;
            if (parent == root) return false;
        }
        return false;
    }

    private void mirrorVerticalRows(boolean editing, boolean expanded) throws ReflectiveOperationException {
        if (editing) {
            settleVerticalRows();
            return;
        }
        PanelAnimation animation = api.animation;
        Object animator = animation.animator.invoke(controller);
        Object chain = animation.elementsChain.invoke(animator);
        // The native overscroll spring can still hold the rows while the rebound chain is idle.
        boolean atRest = expanded && !animation.draggingPastEnd.getBoolean(chain)
                && !(boolean) animation.fractionRunning.invoke(animator)
                && (boolean) animation.isIdle.invoke(animation.springSystem.get(chain));
        if (atRest && !verticalActive) return;
        nativeRows.clear();
        atRest &= readNativeRows(personalMotion, animator, atRest);
        atRest &= readNativeRows(otherMotion, animator, atRest);
        if (atRest) {
            settleVerticalRows();
            return;
        }
        verticalActive = true;
        scroll.setPivotX(scroll.getWidth() / 2f);
        scroll.setPivotY(personal.getPivotY());
        scroll.setScaleX(personal.getScaleX());
        scroll.setScaleY(personal.getScaleY());
        scroll.setTranslationY(personal.getTranslationY());
        grid.mirrorVerticalRows(nativeRows);
        if (!animationBound && !nativeRows.isEmpty()) {
            animationBound = true;
            Log.i(ControlCentreModule.TAG, "Native vertical row poses bound to grid");
        }
    }

    private boolean readNativeRows(Object component, Object animator, boolean checkAtRest)
            throws ReflectiveOperationException {
        PanelAnimation animation = api.animation;
        int count = (int) animation.rowCount.invoke(component);
        boolean atRest = true;
        for (int i = 0; i < count; i++) {
            View row = (View) animation.rowView.invoke(component, i);
            nativeRows.add(PanelAnimation.RowPose.read(row));
            if (checkAtRest && row != null && (boolean) animation.isAnimating.invoke(animator, row)) {
                atRest = false;
                checkAtRest = false;
            }
        }
        return atRest;
    }

    private void settleVerticalRows() {
        if (!verticalActive) return;
        verticalActive = false;
        scroll.setScaleX(1);
        scroll.setScaleY(1);
        scroll.setTranslationY(0);
        grid.settleVerticalRows();
    }

    private void activate() {
        if (!active) {
            originalPersonalAccessibility = personal.getImportantForAccessibility();
            originalOtherAccessibility = other.getImportantForAccessibility();
            personalVisibility = personal.getVisibility();
            otherVisibility = other.getVisibility();
            indicatorVisibility = indicator.getVisibility();
            originalClipChildren = tilePanel.getClipChildren();
            tilePanel.setClipChildren(false);
            tilePanel.addView(scroll, mountParams);
            active = true;
            personal.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            other.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            Log.i(ControlCentreModule.TAG, "Unified tiles mounted in the native panel");
        }
        personalVisibility = hideStock(personal, personalVisibility);
        otherVisibility = hideStock(other, otherVisibility);
        indicatorVisibility = hideStock(indicator, indicatorVisibility);
    }

    private int hideStock(View stock, int original) {
        int visibility = stock.getVisibility();
        if (visibility == View.VISIBLE) stock.setVisibility(View.INVISIBLE);
        return visibility == View.INVISIBLE ? original : visibility;
    }

    private void deactivate() {
        settleVerticalRows();
        scroll.setHorizontalSwipe(false);
        if (!active) return;
        active = false;
        swipeBound = false;
        tilePanel.removeView(scroll);
        tilePanel.setClipChildren(originalClipChildren);
        personal.setImportantForAccessibility(originalPersonalAccessibility);
        other.setImportantForAccessibility(originalOtherAccessibility);
        personal.setVisibility(personalVisibility);
        other.setVisibility(otherVisibility);
        indicator.setVisibility(indicatorVisibility);
        grid.resetHorizontalTargets();
        grid.setListening(false);
    }

    void close() {
        if (closed) return;
        closed = true;
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        settings.unregisterOnSharedPreferenceChangeListener(settingsListener);
        deactivate();
        grid.dispose();
    }

    private void readTiles(Object state) throws ReflectiveOperationException {
        Map<String, Entry> next = new LinkedHashMap<>();
        unsupported = !readEntries(state, next);
        if (!unsupported) {
            List<TileSource> sources = new ArrayList<>();
            next.values().forEach(entry -> sources.add(entry.source()));
            List<TileSource> previous = new ArrayList<>();
            entries.values().forEach(entry -> previous.add(entry.source()));
            if (!sources.equals(previous)) grid.submit(sources);
            entries = next;
        }
    }

    private boolean readEntries(Object state, Map<String, Entry> result) throws ReflectiveOperationException {
        return addTiles(result, (List<?>) api.personalTiles.invoke(state), api.targetPersonal)
                && addTiles(result, (List<?>) api.otherTiles.invoke(state), api.targetOther);
    }

    boolean blocksAddition(Object owner, Object intent) throws ReflectiveOperationException {
        if (owner != model || !enabled || closed || unsupported || !api.addIntent.isInstance(intent)
                || !api.editing.getBoolean(controller)) return false;
        Map<String, Entry> current = new LinkedHashMap<>();
        if (!readEntries(api.normalState.invoke(model), current)) return false;
        if (current.isEmpty()) current.putAll(entries);
        String id = (String) api.catalogSpec.invoke(api.tileMapper, api.addedTile.invoke(intent));
        if (id == null || current.containsKey(id)
                || (SystemControls.SLIDER_SPEC.equals(id)
                && current.containsKey(id + "/brightness"))) return false;
        List<TileLayout.Span> sizes = new ArrayList<>();
        List<TileLayout.Position> positions = new ArrayList<>();
        for (Entry entry : current.values()) {
            sizes.add(savedSize(entry.source()));
            positions.add(preferences.position(entry.source().id()));
        }
        List<TileLayout.Span> newSizes = switch (id) {
            case SystemControls.MEDIA_SPEC -> List.of(preferences.size(id, TileLayout.Span.LARGE));
            case SystemControls.SLIDER_SPEC -> List.of(sliderSize(id + "/brightness"), sliderSize(id + "/volume"));
            default -> {
                TileLayout.Span saved = preferences.size(id, TileLayout.Span.SMALL);
                yield List.of(saved.rows() == 2 && saved.columns() == 2 ? TileLayout.Span.LARGE
                        : saved.rows() == 1 && saved.columns() == 2 ? TileLayout.Span.WIDE
                        : TileLayout.Span.SMALL);
            }
        };
        if (TileLayout.canAdd(TileLayout.restore(sizes, positions), newSizes)) return false;
        Context context = root.getContext();
        Toast.makeText(context, NativeTile.localized(context, "No space within 8 rows",
                "В восьми рядах нет свободного места"), Toast.LENGTH_SHORT).show();
        return true;
    }

    private TileLayout.Span sliderSize(String id) {
        return preferences.size(id, TileLayout.Span.TALL).columns() == 2
                ? TileLayout.Span.LARGE : TileLayout.Span.TALL;
    }

    private TileLayout.Span savedSize(TileSource source) {
        return source.allowedSize(preferences.size(source.id(), source.defaultSize()));
    }

    private boolean addTiles(Map<String, Entry> result, List<?> values, Object target)
            throws ReflectiveOperationException {
        Context context = other.getContext();
        for (Object value : values) {
            Object data = api.data.invoke(value);
            if (data == null) continue;
            if (api.tileViewModel.isInstance(data)) {
                String id = (String) api.spec.invoke(data);
                Object tile = api.tile.invoke(data);
                Entry old = entries.get(id);
                TileSource source = old != null && old.source() instanceof NativeTile nativeTile
                        && nativeTile.wraps(tile) ? old.source() : new NativeTile(api.tileApi, id, context, tile);
                result.put(id, new Entry(source, value, target));
            } else if (data.getClass().getSimpleName().equals("MediaViewModel")) {
                String id = SystemControls.MEDIA_SPEC;
                TileSource media = entries.containsKey(id) ? entries.get(id).source()
                        : new NativeWidgets.Media(api.widgets, api.tileApi, stub, context);
                result.put(id, new Entry(media, value, target));
            } else if (data.getClass().getSimpleName().equals("BrightnessVolumeViewModel")) {
                for (boolean brightness : new boolean[]{true, false}) {
                    String id = SystemControls.SLIDER_SPEC + (brightness ? "/brightness" : "/volume");
                    TileSource slider = entries.containsKey(id) ? entries.get(id).source()
                            : new NativeWidgets.Slider(api.widgets, context, model, brightness, sliderPair);
                    result.put(id, new Entry(slider, value, target));
                }
            } else {
                Log.i(ControlCentreModule.TAG, "[dbg] unknown tile data class: " + data.getClass().getName());
                return false;
            }
        }
        return true;
    }

    private void remove(String id) {
        Entry entry = entries.get(id);
        if (entry == null || !entry.source().removable() || !active) return;
        try {
            if (api.editing.getBoolean(controller) && !api.adding.getBoolean(controller)) {
                api.sendIntent.invoke(model, api.removeIntent.newInstance(entry.data()), entry.target());
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to remove a tile", error);
        }
    }
}
