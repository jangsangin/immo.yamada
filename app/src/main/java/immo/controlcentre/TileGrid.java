package immo.controlcentre;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class TileGrid extends ViewGroup {
    private static final int COLUMNS = TileLayout.COLUMNS;
    private static final Typeface LABEL_FONT = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final int RESIZE_ACTION = View.generateViewId();
    private static final int REMOVE_ACTION = View.generateViewId();
    private static final long DROP_DWELL_MS = 90;
    private static final float HOVER_KEEP_RADIUS = .62f;
    private final Map<String, TileView> tiles = new LinkedHashMap<>();
    private final GridPreferences preferences;
    private final Consumer<String> remove;
    private final ResizeSpring.Api springApi;
    private final NativeReflow reflow;
    private final Object itemAnimator;
    private final Runnable finishResize = this::finishResize;
    private final Runnable continueDragScroll = this::scrollWhileDragging;
    private final Runnable previewOccupiedDrop = this::previewOccupiedDrop;
    private final Runnable restoreAncestorClipping = this::restoreAncestorClipping;
    private final List<Runnable> clipRestorers = new ArrayList<>();
    private static final long CLIP_RESTORE_DELAY_MS = 450;
    private final List<TileView> views = new ArrayList<>();
    private final List<TileLayout.Cell> occupied = new ArrayList<>();
    private final Paint emptyCell = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF moveFrame = new RectF();
    private final RenderEffect[] dragBlur = new RenderEffect[9];
    private final Set<TileLayout.Cell> manuallyPlaced = new HashSet<>();
    private final boolean[] joinedRows = new boolean[TileLayout.MAX_SAVED_ROWS];
    private final int gap;
    private final int resizeOvertravel;
    private final int touchSlop;
    private final RectF resizeStart = new RectF();
    private final RectF dragStart = new RectF();
    private final Map<TileLayout.Span, List<TileLayout.Cell>> resizeChoices = new LinkedHashMap<>();
    private boolean editing;
    private boolean listening;
    private boolean animateLayout;
    private int unit;
    private int gridRows;
    private int contentRows;
    private TileView gesture;
    private int pointer = -1;
    private float downX, downY;
    private float dragDx, dragDy, dragViewportY;
    private boolean resizing, resizeMoved, removing, moving;
    private boolean settling;
    private TileLayout.Span snap;
    private int minWidth, minHeight, maxWidth, maxHeight;
    private TileLayout.Cell dropCell;
    private TileLayout.Cell hoverCell;
    private List<TileLayout.Cell> previewLayout;
    private List<TileLayout.Cell> resizeTargetLayout;
    private FullWidthResize lastFullWidthResize;
    private ResizeSpring spring;

    private record FullWidthResize(TileView tile, TileLayout.Span previousSize,
                                   List<TileLayout.Cell> before, List<TileLayout.Cell> after) {}

    TileGrid(Context context, GridPreferences preferences, Consumer<String> remove,
             ResizeSpring.Api springApi, NativeReflow reflow, Object itemAnimator) {
        super(context);
        this.preferences = preferences;
        this.remove = remove;
        this.springApi = springApi;
        this.reflow = reflow;
        this.itemAnimator = itemAnimator;
        gap = dp(12);
        resizeOvertravel = dp(12);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        for (int i = 1; i < dragBlur.length; i++) {
            float radius = i * .5f * getResources().getDisplayMetrics().density;
            dragBlur[i] = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL);
        }
        setWillNotDraw(false);
        emptyCell.setStyle(Paint.Style.STROKE);
        emptyCell.setStrokeWidth(dp(1));
        setClipChildren(false);
        setClipToPadding(false);
        setPadding(dp(8), dp(6), dp(8), dp(12));
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
    }

    void submit(List<TileSource> sources) {
        Map<String, TileSource> incoming = new LinkedHashMap<>();
        for (TileSource source : sources) incoming.put(source.id(), source);
        if (!new ArrayList<>(tiles.keySet()).equals(new ArrayList<>(incoming.keySet()))) {
            cancelGesture();
        }
        for (String id : List.copyOf(tiles.keySet())) {
            TileView old = tiles.get(id);
            if (incoming.get(id) != old.source) {
                if (old == gesture) cancelGesture();
                old.stop();
                old.cancelMotion();
                old.releaseNativeView();
                removeView(old);
                tiles.remove(id);
            }
        }
        for (TileSource source : sources) {
            if (tiles.containsKey(source.id())) continue;
            TileView view = new TileView(source);
            tiles.put(source.id(), view);
            addView(view);
            if (listening) view.start();
        }
        views.clear();
        for (String id : preferences.legacyOrder()) {
            TileView view = tiles.get(id);
            if (view != null && !views.contains(view)) views.add(view);
        }
        for (TileSource source : sources) {
            TileView view = tiles.get(source.id());
            if (!views.contains(view)) views.add(view);
        }
        views.sort(java.util.Comparator.comparing(view -> view.cell == null));
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(view.cell == null ? view.initialSize : view.cell.span());
            positions.add(view.cell == null ? preferences.position(view.source.id()) : view.cell.position());
        }
        List<TileLayout.Cell> restored = TileLayout.restore(sizes, positions);
        for (int i = 0; i < views.size(); i++) views.get(i).cell = restored.get(i);
        if (views.isEmpty()) occupied.clear();
        else saveLayout();
        requestLayout();
    }

    void setListening(boolean enabled) {
        if (listening == enabled) return;
        listening = enabled;
        if (!enabled) cancelGesture();
        for (TileView view : tiles.values()) {
            if (enabled) view.start(); else view.stop();
        }
    }

    void setEditing(boolean enabled) {
        if (editing == enabled) return;
        cancelGesture();
        editing = enabled;
        for (TileView view : tiles.values()) {
            if (!enabled) view.cancelMotion();
            view.updateAccessibility();
            view.grip.setVisibility(enabled ? VISIBLE : INVISIBLE);
            view.material.invalidate();
            view.caption.invalidate();
            view.invalidate();
        }
        requestLayout();
        invalidate();
    }

    boolean hasTiles() {
        return !views.isEmpty();
    }

    void dispose() {
        removeCallbacks(restoreAncestorClipping);
        restoreAncestorClipping();
        setListening(false);
        for (TileView view : views) {
            view.cancelMotion();
            view.releaseNativeView();
        }
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        unit = Math.max(1, (width - getPaddingLeft() - getPaddingRight()
                - gap * (COLUMNS - 1)) / COLUMNS);
        int rows = 0;
        Arrays.fill(joinedRows, false);
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            TileLayout.Cell cell = previewLayout == null ? view.cell : previewLayout.get(i);
            int x = getPaddingLeft() + cell.column() * pitch();
            int y = getPaddingTop() + cell.row() * pitch();
            int w = spanPixels(cell.span().columns());
            int h = spanPixels(cell.span().rows());
            view.destination.set(x, y, x + w, y + h);
            if (view != gesture) {
                view.syncRenderer(cell.span());
                view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
            rows = Math.max(rows, cell.row() + cell.span().rows());
            if (cell.span().rows() == 2) joinedRows[cell.row()] = true;
        }
        contentRows = rows;
        gridRows = editing ? Math.max(rows, TileLayout.MAX_ROWS) : rows;
        int contentHeight = getPaddingTop() + (gridRows == 0 ? 0 : spanPixels(gridRows)) + getPaddingBottom();
        setMeasuredDimension(width, resolveSize(contentHeight, heightSpec));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (TileView view : views) {
            if (view != gesture) view.place(view.destination, animateLayout);
        }
        animateLayout = false;
    }

    private void saveLayout() {
        Map<String, TileLayout.Cell> saved = new LinkedHashMap<>();
        Set<String> manual = new HashSet<>();
        occupied.clear();
        manuallyPlaced.clear();
        for (TileView view : views) {
            occupied.add(view.cell);
            String id = view.source.id();
            saved.put(id, view.cell);
            if (view.manuallyPlaced) {
                manuallyPlaced.add(view.cell);
                manual.add(id);
            }
        }
        preferences.saveLayout(saved, manual);
    }

    private int pitch() { return unit + gap; }
    private int spanPixels(int span) { return span * pitch() - gap; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private float sp(float value) { return value * getResources().getDisplayMetrics().scaledDensity; }

    PanelAnimation.SwipeTargets horizontalTargets(int scrollY, int viewportHeight, Predicate<String> inLowerPanel) {
        List<TileView> visible = new ArrayList<>();
        if (viewportHeight > 0) {
            for (TileView view : views) {
                // A reattached tile can still have valid bounds before its next layout pass.
                if (view.isAttachedToWindow() && view.getWidth() > 0 && view.getHeight() > 0
                        && view.getVisibility() == VISIBLE && view.getBottom() > scrollY
                        && view.getTop() < scrollY + viewportHeight) visible.add(view);
            }
        }
        visible.sort(Comparator.comparingInt(TileView::getTop).thenComparingInt(TileView::getLeft));
        List<View> all = new ArrayList<>(visible.size());
        List<View> trailing = new ArrayList<>();
        int firstColumn = Integer.MAX_VALUE;
        for (TileView view : visible) {
            all.add(view.verticalContent);
            if (!inLowerPanel.test(view.source.id()) || view.getLeft() > firstColumn) continue;
            if (view.getLeft() < firstColumn) {
                firstColumn = view.getLeft();
                trailing.clear();
            }
            trailing.add(view.verticalContent);
        }
        return new PanelAnimation.SwipeTargets(all, trailing);
    }

    void resetHorizontalTargets() {
        for (TileView view : views) view.verticalContent.setTranslationX(0);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return gesture != null;
        if (gesture != null) cancelGesture();
        if (!editing) return false;
        TileView view = at(event.getX(), event.getY());
        if (view == null) return false;
        gesture = view;
        releaseAncestorClipping();
        view.cancelMotion();
        downX = event.getX();
        downY = event.getY();
        pointer = event.getPointerId(0);
        float x = downX - view.getLeft();
        float y = downY - view.getTop();
        resizing = view.grip.hit(x, y);
        removing = editing && view.source.removable() && x < dp(30) && y < dp(30);
        resizeStart.set(view.getLeft(), view.getTop(), view.getRight(), view.getBottom());
        dragStart.set(resizeStart);
        snap = view.cell.span();
        lockGesture(true);
        view.setTranslationZ(dp(8));
        view.invalidate();
        if (resizing) {
            view.grip.setDragging(true);
            minWidth = maxWidth = spanPixels(snap.columns());
            minHeight = maxHeight = spanPixels(snap.rows());
            List<float[]> stops = new ArrayList<>();
            for (TileLayout.Span size : view.source.resizeSizes()) {
                if (!fits(view, size)) continue;
                List<TileLayout.Cell> layout = size.equals(snap) ? occupied : resizePlacement(view, size);
                if (layout == null) continue;
                int width = spanPixels(size.columns()), height = spanPixels(size.rows());
                minWidth = Math.min(minWidth, width);
                maxWidth = Math.max(maxWidth, width);
                minHeight = Math.min(minHeight, height);
                maxHeight = Math.max(maxHeight, height);
                resizeChoices.put(size, layout);
                stops.add(new float[]{width, height});
            }
            spring = springApi.begin(resizeStart.width(), resizeStart.height(), stops, resizeOvertravel,
                    (w, h) -> drawResizeFrame(view, w, h), () -> post(finishResize), event);
        }
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        TileView view = gesture;
        if (view == null) return false;
        int action = event.getActionMasked();
        int index = event.findPointerIndex(pointer);
        if (action == MotionEvent.ACTION_CANCEL && resizing && resizeMoved && !settling) {
            snap = view.cell.span();
            resizeTargetLayout = null;
            setPreview(null);
            if (settleResize(event)) return true;
        }
        if (action == MotionEvent.ACTION_CANCEL || index == -1
                || (action == MotionEvent.ACTION_POINTER_UP
                && event.getPointerId(event.getActionIndex()) == pointer)) {
            cancelGesture();
            return true;
        }
        float x = event.getX(index), y = event.getY(index);
        float dx = x - downX, dy = y - downY;
        boolean dragged = Math.hypot(dx, dy) > touchSlop;
        if (action == MotionEvent.ACTION_MOVE) {
            if (resizing) {
                resizeMoved |= dragged;
                updateSizeTarget(view, dx, dy);
                float travelX = resistedTravel(dx, resizeStart.width(), spanPixels(snap.columns()));
                float travelY = resistedTravel(dy, resizeStart.height(), spanPixels(snap.rows()));
                if (spring == null || !spring.follow(event, travelX - dx, travelY - dy)) {
                    drawDirectResizeFrame(view, travelX, travelY);
                }
            } else if (!removing && (moving || Math.hypot(dx, dy) > Math.max(dp(14), touchSlop * 1.5f))) {
                if (!moving) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                moving = true;
                dragDx = dx;
                dragDy = dy;
                dragViewportY = getParent() instanceof ScrollView scroller ? y - scroller.getScrollY() : y;
                moveDragTile(view);
                removeCallbacks(continueDragScroll);
                postOnAnimation(continueDragScroll);
            }
        } else if (action == MotionEvent.ACTION_UP) {
            if (resizing && (dragged || resizeMoved)) {
                updateSizeTarget(view, dx, dy);
                TileLayout.Span allowed = view.source.allowedSize(snap);
                if (!snap.equals(allowed)) {
                    snap = allowed;
                    resizeTargetLayout = resizePlacement(view, allowed);
                    setPreview(null);
                }
                if (settleResize(event)) return true;
            } else if (resizing) {
                cycleSize(view);
            } else if (removing && !dragged) {
                remove.accept(view.source.id());
            } else if (moving) {
                commitDrop(view);
            }
            cancelGesture();
        }
        return true;
    }

    private boolean settleResize(MotionEvent event) {
        settling = true;
        pointer = -1;
        if (spring == null || !spring.settle(event, spanPixels(snap.columns()), spanPixels(snap.rows()))) {
            return false;
        }
        lockGesture(false);
        postDelayed(finishResize, 850);
        return true;
    }

    // 끌거나 크기를 바꾸는 타일이 패널 테두리·스크롤 영역 밖으로 나가도 보이도록
    // 화면 루트까지 모든 상위 뷰의 잘라내기를 잠시 끈다.
    private void releaseAncestorClipping() {
        removeCallbacks(restoreAncestorClipping);
        lifted = gesture;
        invalidate();
        if (getParent() instanceof View parentView) parentView.invalidate();
        if (!clipRestorers.isEmpty()) return;
        if (getParent() instanceof Scroller scroller) {
            scroller.setDragOverflow(true);
            clipRestorers.add(() -> scroller.setDragOverflow(false));
        }
        ViewParent parent = getParent();
        unclip(this);
        while (parent instanceof ViewGroup group) {
            unclip(group);
            parent = group.getParent();
        }
    }

    private void unclip(ViewGroup group) {
        boolean children = group.getClipChildren();
        boolean padding = group.getClipToPadding();
        boolean outline = group.getClipToOutline();
        Rect bounds = group.getClipBounds();
        if (!children && !padding && !outline && bounds == null) return;
        group.setClipChildren(false);
        group.setClipToPadding(false);
        group.setClipToOutline(false);
        group.setClipBounds(null);
        group.invalidate();
        clipRestorers.add(() -> {
            group.setClipChildren(children);
            group.setClipToPadding(padding);
            group.setClipToOutline(outline);
            group.setClipBounds(bounds);
            group.invalidate();
        });
    }

    private void restoreAncestorClipping() {
        if (gesture != null) return;
        for (int i = clipRestorers.size() - 1; i >= 0; i--) {
            try {
                clipRestorers.get(i).run();
            } catch (RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to restore panel clipping", error);
            }
        }
        clipRestorers.clear();
        lifted = null;
        invalidate();
    }

    private boolean liftedPass;
    private View lifted;

    private boolean liftsGesture() {
        return lifted != null && lifted.getParent() == this && getParent() instanceof Scroller;
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        // 끄는 중인 타일은 스크롤러가 잘라내기 바깥에서 따로 그린다.
        if (child == lifted && !liftedPass && liftsGesture()) return false;
        return super.drawChild(canvas, child, drawingTime);
    }

    void drawLiftedTile(Canvas canvas, long drawingTime) {
        if (!liftsGesture()) return;
        liftedPass = true;
        try {
            super.drawChild(canvas, lifted, drawingTime);
        } finally {
            liftedPass = false;
        }
    }

    private void lockGesture(boolean lock) {
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(lock);
    }

    private TileView at(float x, float y) {
        for (TileView view : views) {
            if (view.grip.hit(x - view.getLeft(), y - view.getTop())) return view;
        }
        for (TileView view : views) {
            if (x >= view.getLeft() && x < view.getRight()
                    && y >= view.getTop() && y < view.getBottom()) return view;
        }
        return null;
    }

    private void updateSizeTarget(TileView view, float dx, float dy) {
        TileLayout.Span origin = view.cell.span();
        float columns = origin.columns() + dx / pitch(), rows = origin.rows() + dy / pitch();
        if (view.source instanceof NativeWidgets.Media) {
            columns = Math.max(1, Math.min(TileLayout.COLUMNS, columns));
            rows = Math.max(1, Math.min(2, rows));
        }
        TileLayout.Span requested = TileLayout.resizeDetent(snap, resizeChoices.keySet(), columns, rows);
        if (!requested.equals(snap)) {
            resizeTargetLayout = requested.equals(origin) ? null : resizeChoices.get(requested);
            snap = requested;
            if (requested.equals(view.source.allowedSize(requested))) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private void drawDirectResizeFrame(TileView view, float dx, float dy) {
        drawResizeFrame(view, resistedSize(resizeStart.width() + dx, minWidth, maxWidth),
                resistedSize(resizeStart.height() + dy, minHeight, maxHeight));
    }

    private float resistedTravel(float delta, float originalSize, float detentSize) {
        float selected = detentSize - originalSize;
        float stretch = (delta - selected) * .22f;
        return selected + Math.max(-dp(10), Math.min(dp(10), stretch));
    }

    private float resistedSize(float size, int min, int max) {
        float bound = Math.max(min, Math.min(max, size));
        float excess = size - bound;
        return bound + resizeOvertravel * excess / (resizeOvertravel + Math.abs(excess));
    }

    private void drawResizeFrame(TileView view, float width, float height) {
        if (gesture != view || !Float.isFinite(width) || !Float.isFinite(height)) return;
        width = Math.max(minWidth - resizeOvertravel, Math.min(maxWidth + resizeOvertravel, width));
        height = Math.max(minHeight - resizeOvertravel, Math.min(maxHeight + resizeOvertravel, height));
        float targetWidth = spanPixels(snap.columns()), targetHeight = spanPixels(snap.rows());
        boolean vacated = (targetWidth >= resizeStart.width() || width <= targetWidth + gap / 2f)
                && (targetHeight >= resizeStart.height() || height <= targetHeight + gap / 2f);
        setPreview(vacated ? resizeTargetLayout : null);
        float widthProgress = (width - unit) / pitch();
        float heightProgress = (height - unit) / pitch();
        float widthPhase = widthProgress <= 1 ? widthProgress : (widthProgress - 1) / 2;
        float blur = Math.max(transitionPeak(widthPhase), transitionPeak(heightProgress));
        view.blendResize(widthProgress, heightProgress, Math.round(blur * (dragBlur.length - 1)));
        moveFrame.set(resizeStart.left, resizeStart.top, resizeStart.left + width, resizeStart.top + height);
        view.place(moveFrame, false);
        view.placeActiveBadge();
    }

    private static float transitionPeak(float progress) {
        float distance = 1 - 2 * clampedProgress(progress);
        return 1 - distance * distance;
    }

    private static float clampedProgress(float progress) {
        return Math.max(0, Math.min(1, progress));
    }

    private static float blendProgress(float progress) {
        float value = clampedProgress(progress);
        return value * value * (3 - 2 * value);
    }

    private boolean fits(TileView view, TileLayout.Span size) {
        int limit = Math.max(TileLayout.MAX_ROWS, view.cell.row() + view.cell.span().rows());
        return view.cell.row() + size.rows() <= limit
                && TileLayout.isWithinGrid(view.cell.resize(size));
    }

    private TileLayout.Cell findDrop(TileView view, float dx, float dy) {
        int column = Math.round((dragStart.left + dx - getPaddingLeft()) / pitch());
        int row = Math.round((dragStart.top + dy - getPaddingTop()) / pitch());
        TileLayout.Cell candidate = new TileLayout.Cell(new TileLayout.Position(column, row), view.cell.span());
        return row <= TileLayout.MAX_ROWS - candidate.span().rows() && TileLayout.isWithinGrid(candidate)
                ? candidate : null;
    }

    private void moveDragTile(TileView view) {
        moveFrame.set(dragStart);
        moveFrame.offset(dragDx, dragDy);
        view.place(moveFrame, false);
        TileLayout.Cell target = findDrop(view, dragDx, dragDy);
        // 칸 경계에서 손가락이 조금 흔들려도 미리보기가 왔다 갔다 하지 않도록 유지한다.
        if (hoverCell != null && !Objects.equals(target, hoverCell)
                && nearDrop(hoverCell, dragDx, dragDy, HOVER_KEEP_RADIUS)) {
            target = hoverCell;
        }
        if (Objects.equals(target, hoverCell)) {
            invalidate();
            return;
        }
        removeCallbacks(previewOccupiedDrop);
        hoverCell = target;
        dropCell = null;
        if (target == null || target.equals(view.cell)) {
            setPreview(null);
        } else if (TileLayout.isFree(target, occupied, view.cell)) {
            setPreview(null);
            dropCell = target;
        } else {
            // 다른 타일 위에 올라가면 잠깐 뒤 그 타일들을 밀어내 자리를 비워준다.
            postDelayed(previewOccupiedDrop, DROP_DWELL_MS);
        }
        invalidate();
    }

    private boolean nearDrop(TileLayout.Cell target, float dx, float dy, float radius) {
        float x = getPaddingLeft() + target.column() * pitch();
        float y = getPaddingTop() + target.row() * pitch();
        return Math.hypot(dragStart.left + dx - x, dragStart.top + dy - y) <= pitch() * radius;
    }

    private void previewOccupiedDrop() {
        if (!moving || gesture == null || hoverCell == null) return;
        List<TileLayout.Cell> displaced = TileLayout.afterMove(occupied, gesture.cell, hoverCell);
        if (displaced == null) return;
        dropCell = hoverCell;
        setPreview(displaced);
        invalidate();
    }

    private void setPreview(List<TileLayout.Cell> cells) {
        if (previewLayout == cells) return;
        previewLayout = cells;
        animateLayout = true;
        requestLayout();
    }

    private void commitDrop(TileView view) {
        TileLayout.Cell target = hoverCell;
        if (target == null || target.equals(view.cell)) return;
        if (TileLayout.isFree(target, occupied, view.cell)) {
            view.cell = target;
        } else {
            List<TileLayout.Cell> layout = previewLayout != null && target.equals(dropCell)
                    ? previewLayout : TileLayout.afterMove(occupied, view.cell, target);
            if (layout == null) return;
            for (int i = 0; i < views.size(); i++) views.get(i).cell = layout.get(i);
        }
        view.manuallyPlaced = true;
        saveLayout();
    }

    private void scrollWhileDragging() {
        if (!moving || gesture == null || !(getParent() instanceof ScrollView scroller)) return;
        int edge = dp(48);
        int delta = dragViewportY < edge ? -dp(6)
                : dragViewportY > scroller.getHeight() - edge ? dp(6) : 0;
        if (delta == 0) return;
        int oldY = scroller.getScrollY();
        scroller.scrollBy(0, delta);
        int actual = scroller.getScrollY() - oldY;
        if (actual == 0) return;
        dragDy += actual;
        moveDragTile(gesture);
        postOnAnimation(continueDragScroll);
    }

    private void finishResize() {
        if (settling) cancelGesture();
    }

    private void cancelGesture() {
        if (gesture == null) return;
        TileView view = gesture;
        removeCallbacks(finishResize);
        removeCallbacks(continueDragScroll);
        removeCallbacks(previewOccupiedDrop);
        if (settling) changeSize(view, snap);
        if (spring != null) {
            spring.close();
            spring = null;
        }
        view.grip.setDragging(false);
        if (resizing) view.finishResizeVisual();
        view.setTranslationZ(0);
        gesture = null;
        pointer = -1;
        moving = resizing = resizeMoved = removing = settling = false;
        previewLayout = null;
        resizeTargetLayout = null;
        resizeChoices.clear();
        hoverCell = null;
        dropCell = null;
        animateLayout = true;
        lockGesture(false);
        // 제자리로 돌아가는 애니메이션이 끝난 뒤에 원래 클리핑을 되돌린다.
        removeCallbacks(restoreAncestorClipping);
        postDelayed(restoreAncestorClipping, CLIP_RESTORE_DELAY_MS);
        view.invalidate();
        invalidate();
        requestLayout();
    }

    private List<TileLayout.Cell> resizePlacement(TileView view, TileLayout.Span size) {
        if (lastFullWidthResize != null && lastFullWidthResize.tile() == view
                && lastFullWidthResize.previousSize().equals(size) && lastFullWidthResize.after().equals(occupied)) {
            return lastFullWidthResize.before();
        }
        return TileLayout.afterResize(occupied, view.cell, size, manuallyPlaced);
    }

    private boolean changeSize(TileView view, TileLayout.Span size) {
        previewLayout = null;
        TileLayout.Span previousSize = view.cell.span();
        if (size.equals(previousSize) || !fits(view, size)) return false;
        List<TileLayout.Cell> resized = resizePlacement(view, size);
        if (resized == null) return false;
        lastFullWidthResize = size.columns() == COLUMNS && previousSize.columns() == COLUMNS
                ? new FullWidthResize(view, previousSize, List.copyOf(occupied), resized) : null;
        for (int i = 0; i < views.size(); i++) views.get(i).cell = resized.get(i);
        saveLayout();
        animateLayout = true;
        requestLayout();
        return true;
    }

    private void cycleSize(TileView view) {
        List<TileLayout.Span> sizes = view.source.resizeSizes();
        for (int i = 1; i < sizes.size(); i++) {
            TileLayout.Span next = sizes.get((sizes.indexOf(view.cell.span()) + i) % sizes.size());
            if (next.equals(view.source.allowedSize(next)) && changeSize(view, next)) return;
        }
    }

    void mirrorVerticalRows(List<PanelAnimation.RowPose> nativeRows) {
        PanelAnimation.RowPose pose = PanelAnimation.RowPose.REST;
        for (PanelAnimation.RowPose candidate : nativeRows) {
            if (candidate != null) {
                pose = candidate;
                break;
            }
        }
        float previousBottom = Float.NEGATIVE_INFINITY;
        for (int first = 0; first < contentRows; ) {
            int end = first + 1;
            while (end < contentRows && joinedRows[end - 1]) end++;
            if (!nativeRows.isEmpty()) {
                PanelAnimation.RowPose candidate = nativeRows.get(Math.min(first, nativeRows.size() - 1));
                if (candidate != null) pose = candidate;
            }
            float bandTop = getPaddingTop() + first * pitch();
            float pivot = clampedProgress(pose.pivot()) * unit;
            float proposedTop = bandTop + pose.offset() + pivot * (1 - pose.scale());
            // A tile spanning two rows makes both rows share a single native motion target.
            float clearance = Math.max(0, previousBottom - proposedTop);
            for (TileView view : views) {
                if (view.cell.row() >= first && view.cell.row() < end) {
                    view.mirrorVerticalPose(pose, bandTop + pivot - view.getTop(), clearance);
                }
            }
            previousBottom = proposedTop + clearance + spanPixels(end - first) * pose.scale();
            first = end;
        }
    }

    void settleVerticalRows() {
        for (TileView view : views) {
            view.mirrorVerticalPose(PanelAnimation.RowPose.REST, view.getHeight() / 2f, 0);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!editing) return;
        Rect clip = canvas.getClipBounds();
        int first = Math.max(0, (clip.top - getPaddingTop()) / pitch());
        int last = Math.min(gridRows, (clip.bottom - getPaddingTop()) / pitch() + 1);
        for (int row = first; row < last; row++) {
            for (int col = 0; col < COLUMNS; col++) {
                TileLayout.Cell cell = new TileLayout.Cell(new TileLayout.Position(col, row), TileLayout.Span.SMALL);
                if (!TileLayout.isFree(cell, occupied, null)) continue;
                drawCell(canvas, cell, 0x32dee7ef);
            }
        }
        if (dropCell != null) drawCell(canvas, dropCell, 0xc3b7ddfa);
    }

    private void drawCell(Canvas canvas, TileLayout.Cell cell, int color) {
        float x = getPaddingLeft() + cell.column() * pitch();
        float y = getPaddingTop() + cell.row() * pitch();
        float inset = dp(2);
        emptyCell.setColor(color);
        canvas.drawRoundRect(x + inset, y + inset, x + spanPixels(cell.span().columns()) - inset,
                y + spanPixels(cell.span().rows()) - inset, dp(18), dp(18), emptyCell);
    }

    private String localized(String english, String russian) {
        return getResources().getConfiguration().getLocales().get(0).getLanguage().equals("ru")
                ? russian : english;
    }

    static final class Scroller extends ScrollView {
        private boolean dragOverflow;

        void setDragOverflow(boolean overflow) {
            if (dragOverflow == overflow) return;
            dragOverflow = overflow;
            invalidate();
        }

        private final int slop;
        private final Rect drawBounds = new Rect();
        private float startX, startY, rawStartX, rawStartY;
        private boolean vertical, horizontal, scrollGesture, catalogOpen, horizontalSwipe;

        Scroller(Context context) {
            super(context);
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
            setFillViewport(false);
            setVerticalScrollBarEnabled(false);
            setClipToPadding(false);
            setClipChildren(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setClickable(true);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (catalogOpen) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    startX = event.getX();
                    startY = event.getY();
                    rawStartX = event.getRawX();
                    rawStartY = event.getRawY();
                    vertical = horizontal = false;
                    scrollGesture = canScrollVertically(-1) || canScrollVertically(1);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (!vertical && !horizontal) {
                        float dx = Math.abs(event.getX() - startX);
                        float dy = event.getY() - startY;
                        if (dx > slop && dx >= Math.abs(dy)) horizontal = true;
                        else if (Math.abs(dy) > slop && Math.abs(dy) > dx
                                && canScrollVertically(dy < 0 ? 1 : -1)) {
                            vertical = true;
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scrollGesture = false;
            }
            return super.dispatchTouchEvent(event);
        }

        boolean wantsVerticalMove(MotionEvent event) {
            if (catalogOpen || !scrollGesture || horizontal || event.getActionMasked() != MotionEvent.ACTION_MOVE
                    || event.getPointerCount() != 1) return false;
            float dy = event.getRawY() - rawStartY;
            float dx = Math.abs(event.getRawX() - rawStartX);
            return vertical || (Math.abs(dy) > slop && Math.abs(dy) > dx
                    && canScrollVertically(dy < 0 ? 1 : -1));
        }

        void setCatalogOpen(boolean open) {
            if (catalogOpen == open) return;
            catalogOpen = open;
            scrollGesture = false;
            setImportantForAccessibility(open ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }

        void setHorizontalSwipe(boolean active) {
            if (horizontalSwipe == active) return;
            horizontalSwipe = active;
            invalidate();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            return !horizontal && super.onInterceptTouchEvent(event);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int save = canvas.save();
            if (horizontalSwipe) {
                // ColorOS can move the page to its endpoint before the tile springs settle.
                int overflow = getRootView().getWidth();
                drawBounds.set(-overflow, 0, getWidth() + overflow, 0);
            } else {
                canvas.getClipBounds(drawBounds);
            }
            canvas.clipRect(drawBounds.left, getScrollY(), drawBounds.right, getScrollY() + getHeight());
            super.dispatchDraw(canvas);
            canvas.restoreToCount(save);
            // 끌고 있는 타일만 스크롤 영역 잘라내기 밖에서 한 번 더(맨 위에) 그린다.
            if (dragOverflow && getChildCount() > 0 && getChildAt(0) instanceof TileGrid grid) {
                int lifted = canvas.save();
                canvas.translate(grid.getLeft() - grid.getScrollX(), grid.getTop() - grid.getScrollY());
                grid.drawLiftedTile(canvas, getDrawingTime());
                canvas.restoreToCount(lifted);
            }
        }
    }

    private final class TileView extends FrameLayout {
        final TileSource source;
        final RectF destination = new RectF();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final RectF surface = new RectF();
        final TileLayout.Span initialSize;
        final FrameLayout verticalContent;
        final FrameLayout material;
        final View caption;
        final ResizeGrip grip;
        final View[] renderers = new View[TileLayout.SIZES.size()];
        final View[] rendererContent = new View[renderers.length];
        final View[] rendererBadges = new View[renderers.length];
        final Rect badgeBounds = new Rect();
        final boolean[] rendererTried = new boolean[renderers.length];
        TileLayout.Cell cell;
        TileSource.State state;
        Object motion;
        int blurStep;
        int morphGlyphVisibility;
        boolean observing, manuallyPlaced, blending, activeMorph;
        float widthBlend, heightBlend, fullWidthBlend;
        float morphGlyphX, morphGlyphY, morphGlyphSize;
        View nativeView;
        TileLayout.Span renderedSpan;

        TileView(TileSource source) {
            super(TileGrid.this.getContext());
            this.source = source;
            initialSize = source.allowedSize(preferences.size(source.id(), source.defaultSize()));
            manuallyPlaced = preferences.manuallyPlaced(source.id());
            setClipChildren(false);
            setClipToPadding(false);
            verticalContent = new FrameLayout(getContext()) {
                @Override protected void dispatchDraw(Canvas canvas) {
                    super.dispatchDraw(canvas);
                    if (editing) drawRemoveHandle(canvas);
                }
            };
            verticalContent.setClipChildren(false);
            addView(verticalContent, new FrameLayout.LayoutParams(-1, -1));
            material = new FrameLayout(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    if (nativeView == null) drawFallback(canvas);
                }
            };
            material.setWillNotDraw(false);
            verticalContent.addView(material, new FrameLayout.LayoutParams(-1, -1));
            caption = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawMaterialContent(canvas);
                }
            };
            caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(caption, new FrameLayout.LayoutParams(-1, -1));
            grip = new ResizeGrip(getContext());
            grip.setVisibility(editing ? VISIBLE : INVISIBLE);
            FrameLayout.LayoutParams gripParams = new FrameLayout.LayoutParams(dp(30), dp(30),
                    Gravity.BOTTOM | Gravity.RIGHT);
            verticalContent.addView(grip, gripParams);
            setFocusable(true);
            setOnClickListener(v -> {
                if (!editing && state != null && state.state() != 0) source.click(v);
            });
            setOnLongClickListener(v -> {
                if (editing || state == null || !state.longClick()) return false;
                source.longClick(v);
                return true;
            });
            updateAccessibility();
        }

        void syncRenderer(TileLayout.Span next) {
            if (next.equals(renderedSpan) && !blending) return;
            endActiveMorph();
            if (source.reuseViewOnResize() && nativeView != null) {
                source.resizeView(nativeView, next);
                renderedSpan = next;
                blending = false;
                updateAccessibility();
                return;
            }
            int slot = TileLayout.SIZES.indexOf(next);
            View replacement = obtainRenderer(slot);
            for (int i = 0; i < renderers.length; i++) {
                if (i != slot) releaseRenderer(i);
            }
            renderedSpan = next;
            nativeView = replacement;
            if (nativeView != null) nativeView.setAlpha(1);
            blending = false;
            updateAccessibility();
            material.invalidate();
            caption.invalidate();
        }

        private View obtainRenderer(int slot) {
            if (rendererTried[slot]) return renderers[slot];
            rendererTried[slot] = true;
            View renderer = source.createView(TileLayout.SIZES.get(slot));
            if (renderer != null) {
                renderers[slot] = renderer;
                rendererContent[slot] = source.resizeContent(renderer);
                if (source instanceof NativeTile tile) rendererBadges[slot] = tile.resizeBadge(renderer);
                if (blurStep != 0 && rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(dragBlur[blurStep]);
                }
                renderer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                material.addView(renderer, new FrameLayout.LayoutParams(-1, -1));
            }
            return renderer;
        }

        void releaseNativeView() {
            endActiveMorph();
            for (int i = 0; i < renderers.length; i++) releaseRenderer(i);
            nativeView = null;
            renderedSpan = null;
        }

        private void releaseRenderer(int slot) {
            View renderer = renderers[slot];
            if (renderer != null) {
                if (rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(null);
                    rendererContent[slot] = null;
                }
                material.removeView(renderer);
                source.releaseView(renderer);
                renderers[slot] = null;
                rendererBadges[slot] = null;
            }
            rendererTried[slot] = false;
        }

        void blendResize(float width, float height, int blur) {
            if (nativeView instanceof MediaTileLayout media) {
                media.setResizing(true);
                return;
            }
            blending = true;
            widthBlend = blendProgress(width);
            heightBlend = blendProgress(height);
            fullWidthBlend = source instanceof NativeWidgets.Media ? blendProgress((width - 1) / 2) : 0;
            if (!activeMorph && nativeView != null && source instanceof NativeTile
                    && state != null && state.state() == 2) {
                View compact = obtainRenderer(0);
                if (compact != null) {
                    activeMorph = true;
                    compact.setLayoutParams(new FrameLayout.LayoutParams(unit, unit, Gravity.TOP | Gravity.LEFT));
                    compact.setPivotX(0);
                    compact.setPivotY(0);
                    View glyph = rendererContent[0];
                    if (glyph != null) {
                        morphGlyphVisibility = glyph.getVisibility();
                        glyph.setRenderEffect(null);
                        glyph.setVisibility(INVISIBLE);
                    }
                }
            }
            if (nativeView != null && !source.reuseViewOnResize()) {
                for (int i = 0; i < renderers.length; i++) {
                    TileLayout.Span span = TileLayout.SIZES.get(i);
                    float alpha = renderWeight(span);
                    View renderer = alpha > .005f ? obtainRenderer(i) : renderers[i];
                    if (renderer != null) renderer.setAlpha(activeMorph && i == 0 ? 1 : alpha);
                    if (activeMorph && i != 0 && rendererBadges[i] != null) rendererBadges[i].setAlpha(0);
                }
                if (activeMorph && material.getChildAt(material.getChildCount() - 1) != renderers[0]) {
                    renderers[0].bringToFront();
                }
            }
            setResizeBlur(blur);
            material.invalidate();
            caption.invalidate();
        }

        private float renderWeight(TileLayout.Span span) {
            float x = switch (span.columns()) {
                case 4 -> fullWidthBlend;
                case 2 -> widthBlend - fullWidthBlend;
                default -> 1 - widthBlend;
            };
            float y = span.rows() == 2 ? heightBlend : 1 - heightBlend;
            return x * y;
        }

        void placeActiveBadge() {
            if (!activeMorph) return;
            float compactWeight = renderWeight(TileLayout.Span.SMALL);
            float width = Math.min(unit, getWidth()) * compactWeight;
            float height = Math.min(unit, getHeight()) * compactWeight;
            float centerX = width / 2, centerY = height / 2;
            View glyph = rendererContent[0];
            float glyphSize = glyph == null ? 0 : glyph.getWidth() * compactWeight;
            for (int slot = 1; slot < rendererBadges.length; slot++) {
                TileLayout.Span span = TileLayout.SIZES.get(slot);
                float weight = renderWeight(span);
                if (weight == 0) continue;
                float diameter = unit * .67f;
                float x = dp(15) + diameter / 2f;
                float y = span.rows() == 1 ? unit / 2f : x;
                View badge = rendererBadges[slot];
                if (badge != null && badge.getWidth() > 0) {
                    badge.getDrawingRect(badgeBounds);
                    material.offsetDescendantRectToMyCoords(badge, badgeBounds);
                    diameter = Math.min(badgeBounds.width(), badgeBounds.height());
                    x = badgeBounds.exactCenterX();
                    y = badgeBounds.exactCenterY()
                            - (span.rows() == 1 ? (getHeight() - unit) / 2f : 0);
                }
                centerX += x * weight;
                centerY += y * weight;
                width += diameter * weight;
                height += diameter * weight;
                View targetGlyph = rendererContent[slot];
                glyphSize += weight * (targetGlyph != null && targetGlyph.getWidth() > 0
                        ? targetGlyph.getWidth() : diameter * .54f);
            }
            View compact = renderers[0];
            float xScale = width / unit, yScale = height / unit;
            compact.setScaleX(xScale);
            compact.setScaleY(yScale);
            compact.setTranslationX(centerX - width / 2);
            compact.setTranslationY(centerY - height / 2);
            morphGlyphX = centerX;
            morphGlyphY = centerY;
            morphGlyphSize = glyphSize;
            caption.invalidate();
        }

        private void endActiveMorph() {
            if (!activeMorph) return;
            activeMorph = false;
            View compact = renderers[0];
            compact.setTranslationX(0);
            compact.setTranslationY(0);
            compact.setScaleX(1);
            compact.setScaleY(1);
            compact.resetPivot();
            compact.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            if (rendererContent[0] != null) {
                rendererContent[0].setVisibility(morphGlyphVisibility);
            }
            for (int i = 1; i < rendererBadges.length; i++) {
                if (rendererBadges[i] != null) rendererBadges[i].setAlpha(1);
            }
        }

        void finishResizeVisual() {
            if (nativeView instanceof MediaTileLayout media) media.setResizing(false);
            setResizeBlur(0);
            syncRenderer(cell.span());
            material.invalidate();
            caption.invalidate();
        }

        private void setResizeBlur(int step) {
            if (blurStep == step) return;
            blurStep = step;
            caption.setRenderEffect(dragBlur[step]);
            for (int i = 0; i < rendererContent.length; i++) {
                View content = rendererContent[i];
                if (content != null && !(activeMorph && i == 0)) content.setRenderEffect(dragBlur[step]);
            }
        }

        boolean usesNativeTouch() {
            return nativeView != null && source.nativeTouch(renderedSpan)
                    && !(source instanceof NativeTile && renderedSpan.equals(TileLayout.Span.LARGE));
        }

        void updateAccessibility() {
            boolean wrapped = !editing && usesNativeTouch();
            setImportantForAccessibility(wrapped ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_YES);
            if (nativeView != null) nativeView.setImportantForAccessibility(wrapped
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            return !usesNativeTouch() || super.onInterceptTouchEvent(event);
        }

        void start() {
            if (observing) return;
            observing = true;
            source.start(next -> {
                if (!observing) return;
                state = next;
                for (View renderer : renderers) {
                    if (renderer != null) source.updateView(renderer);
                }
                setContentDescription(next.label());
                setStateDescription(next.status());
                material.invalidate();
                caption.invalidate();
            });
        }

        void stop() {
            if (!observing) return;
            observing = false;
            source.stop();
        }

        void place(RectF target, boolean animate) {
            if (animate && !isLaidOut()) animate = false;
            if (target == destination && !animate && isLaidOut() && !isLayoutRequested() && getLeft() == target.left
                    && getTop() == target.top && getRight() == target.right && getBottom() == target.bottom) return;
            float x = getX(), y = getY();
            cancelMotion();
            layoutAt(target.left, target.top, target.right, target.bottom);
            if (animate && (Math.abs(x - target.left) > 1 || Math.abs(y - target.top) > 1)) {
                motion = reflow.move(itemAnimator, this, x - target.left, y - target.top);
            }
        }

        void cancelMotion() {
            if (motion != null) {
                reflow.cancel(motion);
                motion = null;
                setTranslationX(0);
                setTranslationY(0);
            }
        }

        private void layoutAt(float left, float top, float right, float bottom) {
            int x = Math.round(left), y = Math.round(top);
            int r = Math.round(right), b = Math.round(bottom);
            if (isLayoutRequested() || getMeasuredWidth() != r - x || getMeasuredHeight() != b - y) {
                measure(MeasureSpec.makeMeasureSpec(r - x, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(b - y, MeasureSpec.EXACTLY));
            }
            layout(x, y, r, b);
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (nativeView instanceof MediaTileLayout media) {
                media.setGridMetrics(unit, pitch());
            } else if (nativeView != null && source.reuseViewOnResize()) {
                // The native slider resolves its corner radius during measurement.
                float widthProgress = clampedProgress((MeasureSpec.getSize(widthSpec) - unit) / (float) pitch());
                source.updateShape(nativeView, widthProgress);
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            float widthProgress = clampedProgress((getWidth() - unit) / (float) pitch());
            float heightProgress = clampedProgress((getHeight() - unit) / (float) pitch());
            float corner = Math.min(getWidth(), getHeight())
                    * (.5f - .28f * Math.min(widthProgress, heightProgress));
            if (source instanceof NativeTile tile) {
                float round = Math.min(getWidth(), getHeight()) / 2f;
                float radius = corner;
                for (int i = 0; i < renderers.length; i++) {
                    if (renderers[i] != null && TileLayout.SIZES.get(i).rows() == 2) {
                        radius = tile.updateSquareMaterial(renderers[i], radius);
                    }
                }
                corner = round + (radius - round) * Math.min(widthProgress, heightProgress);
            } else if (source instanceof NativeWidgets.Media media && nativeView != null) {
                corner = media.cornerRadius(nativeView, corner);
            }
            grip.followCorner(Math.max(dp(2), corner));
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!editing && state != null && state.secondary() && cell.span().equals(TileLayout.Span.WIDE)
                    && event.getActionMasked() == MotionEvent.ACTION_UP
                    && event.getX() >= getWidth() * .52f && isPressed()) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.onTouchEvent(cancel);
                cancel.recycle();
                source.secondaryClick(this);
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(editing ? View.class.getName() : android.widget.Button.class.getName());
            if (editing) {
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(RESIZE_ACTION,
                        localized("Change size", "Изменить размер")));
                if (source.removable()) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REMOVE_ACTION,
                            localized("Remove", "Удалить")));
                }
            }
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (editing && action == RESIZE_ACTION) {
                cycleSize(this);
                return true;
            }
            if (editing && action == REMOVE_ACTION && source.removable()) {
                remove.accept(source.id());
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        private void drawFallback(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            float radius = Math.min(w, h) * (.49f - .17f * Math.min(
                    Math.max(0, (w - unit) / pitch()), Math.max(0, (h - unit) / pitch())));
            boolean compact = state != null && w < unit + gap * 1.7f && h < unit + gap * 1.7f;
            boolean active = state != null && (state.state() == 2 || state.state() == 101);
            surface.set(0.7f, 0.7f, w - .7f, h - .7f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(active ? (compact ? 0xfff2f6ff : 0xb632547d) : 0x7b243447);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(editing ? 0x88e4eeff : 0x40e4eeff);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        void mirrorVerticalPose(PanelAnimation.RowPose pose, float pivot, float clearance) {
            verticalContent.setPivotX(getWidth() / 2f);
            verticalContent.setPivotY(pivot);
            verticalContent.setScaleX(pose.scale());
            verticalContent.setScaleY(pose.scale());
            verticalContent.setTranslationY(pose.offset() + clearance);
            verticalContent.setTransitionAlpha(pose.alpha());
        }

        private void drawMaterialContent(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w == 0 || h == 0 || state == null || renderedSpan == null) return;
            if (nativeView == null) {
                boolean compact = w < unit + gap * 1.7f && h < unit + gap * 1.7f;
                drawIcon(canvas, w, h, compact, state.state() == 2 || state.state() == 101);
                drawCaptions(canvas, w, h);
            } else if (source instanceof NativeTile) {
                drawCaptions(canvas, w, h);
                if (activeMorph) drawMorphGlyph(canvas);
            } else if (!source.reuseViewOnResize()) {
                float customAlpha = blending ? 1 - renderWeight(TileLayout.Span.LARGE)
                        - renderWeight(TileLayout.Span.FULL_WIDE) - renderWeight(TileLayout.Span.FULL_LARGE)
                        : usesNativeTouch() ? 0 : 1;
                if (customAlpha > .005f) {
                    int layer = customAlpha < 1
                            ? canvas.saveLayerAlpha(0, 0, w, h, Math.round(255 * customAlpha))
                            : canvas.save();
                    drawIcon(canvas, w, h, renderedSpan.equals(TileLayout.Span.SMALL), false);
                    drawCaptions(canvas, w, h);
                    canvas.restoreToCount(layer);
                }
            }
        }

        private void drawMorphGlyph(Canvas canvas) {
            View glyph = rendererContent[0];
            if (glyph == null || morphGlyphSize <= 0 || glyph.getWidth() == 0) return;
            float scale = morphGlyphSize / glyph.getWidth();
            int save = canvas.save();
            canvas.translate(morphGlyphX - morphGlyphSize / 2,
                    morphGlyphY - glyph.getHeight() * scale / 2);
            canvas.scale(scale, scale);
            glyph.draw(canvas);
            canvas.restoreToCount(save);
        }

        private void drawCaptions(Canvas canvas, float w, float h) {
            float wide = blending ? widthBlend : renderedSpan.columns() == 2 ? 1 : 0;
            float tall = blending ? heightBlend : renderedSpan.rows() == 2 ? 1 : 0;
            float visible = 1 - (1 - tall) * (1 - wide);
            if (visible < .005f) return;
            float start = Math.min(dp(65), w * .46f);
            float left = start + (dp(14) - start) * tall;
            float middle = h / 2 - dp(3);
            float baseline = middle + (h - dp(34) - middle) * tall;
            float maxWidth = w - left - dp(12);
            int alpha = Math.round(255 * visible) << 24;
            drawText(canvas, state.label(), left, baseline, maxWidth, sp(14),
                    alpha | 0xf5f5f5, LABEL_FONT);
            drawText(canvas, state.status(), left, baseline + dp(17), maxWidth, sp(12),
                    (Math.round(255 * visible * .8f) << 24) | 0xe9edf2,
                    Typeface.DEFAULT);
        }

        private void drawIcon(Canvas canvas, float w, float h, boolean compact, boolean active) {
            float iconSize = Math.min(unit * .37f, dp(36));
            float horizontal = Math.max(0, Math.min(1, (w - unit) / pitch()));
            float vertical = Math.max(0, Math.min(1, (h - unit) / pitch()));
            float ix = w / 2 + (dp(27) - w / 2) * horizontal;
            float iy = h / 2 + (dp(28) - h / 2) * vertical;
            int iconColor = active && compact ? state.tint() : Color.WHITE;
            if (state.state() == 0) iconColor = 0xff99a3ae;
            if (state.icon() != null) {
                state.icon().setTint(iconColor);
                state.icon().setBounds(Math.round(ix - iconSize / 2), Math.round(iy - iconSize / 2),
                        Math.round(ix + iconSize / 2), Math.round(iy + iconSize / 2));
                state.icon().draw(canvas);
            } else {
                text.setColor(iconColor);
                text.setTextSize(iconSize);
                text.setTypeface(Typeface.DEFAULT);
                text.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(state.glyph(), ix, iy - (text.ascent() + text.descent()) / 2, text);
            }
        }

        private void drawText(Canvas canvas, CharSequence content, float left, float baseline, float maxWidth,
                              float size, int color, Typeface font) {
            if (TextUtils.isEmpty(content) || maxWidth <= 0) return;
            text.setColor(color);
            text.setTextSize(size);
            text.setTypeface(font);
            text.setTextAlign(Paint.Align.LEFT);
            CharSequence line = TextUtils.ellipsize(content, text, maxWidth, TextUtils.TruncateAt.END);
            canvas.drawText(line, 0, line.length(), left, baseline, text);
        }

        private void drawRemoveHandle(Canvas canvas) {
            if (!source.removable()) return;
            paint.setColor(0xffe6edf9);
            canvas.drawCircle(dp(10), dp(10), dp(9), paint);
            paint.setColor(0xff304258);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(dp(6), dp(10), dp(14), dp(10), paint);
        }
    }
}
