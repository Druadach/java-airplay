package com.github.serezhka.airplay.app.gstreamer.display;

import com.github.serezhka.airplay.app.common.display.FullscreenController.State;
import com.github.serezhka.airplay.app.common.support.PlayerWindowDefaults;
import lombok.extern.slf4j.Slf4j;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * One fullscreen frame for mirror and streamed video.
 * <p>
 * Both pictures stay in the frame. A switch raises the layer that should be seen.
 * The frame is not hidden, resized, or taken out of fullscreen between pictures —
 * that is what flashes the desktop and lets a sink open a second window.
 */
@Slf4j
public final class GstFullscreenWindow {

    /** Under the current picture. The sink draws here without being seen. */
    public static final int LAYER_UNDER = 1;
    /** The picture the viewer sees, unless a hold is covering it. */
    public static final int LAYER_FRONT = 2;
    /** Frozen frame held over a retarget so the canvas can go black underneath. */
    public static final int LAYER_HOLD = 3;

    // Only the immutable snapshot is read by control threads.
    private static volatile State state = new State(true, true);
    private static final List<Consumer<Boolean>> listeners = new ArrayList<>();
    private static JFrame host;
    private static JLayeredPane stage;
    private static StillCanvas still;
    private static JPanel title;
    private static JPanel grip;
    private static Rectangle windowBounds;
    private static boolean revealed;
    private static boolean closing;
    private static boolean correcting;
    private static boolean x11Fullscreen;
    private static KeyEventDispatcher fullscreenKeys;
    private static volatile boolean uiTouched;
    private static volatile Runnable closeAction;

    public static void setCloseAction(Runnable action) {
        closeAction = action;
    }

    public static JFrame host() {
        JFrame[] result = new JFrame[1];
        onEdt(() -> result[0] = ensureHost());
        return result[0];
    }

    private static JFrame ensureHost() {
        if (host == null) {
            uiTouched = true;
            JFrame window = new JFrame("JavaAirPlay");
            // Changing decorations would require disposing both the frame and video peers.
            window.setUndecorated(true);
            window.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
            window.getContentPane().setBackground(Color.BLACK);
            window.getContentPane().setLayout(new BorderLayout());
            JLayeredPane pane = new JLayeredPane();
            pane.setBackground(Color.BLACK);
            pane.setOpaque(true);
            window.getContentPane().add(pane, BorderLayout.CENTER);
            title = new JPanel(new BorderLayout());
            title.setBackground(new Color(0xF3F3F3));
            title.setPreferredSize(new Dimension(0, 30));
            JLabel titleLabel = new JLabel("  JavaAirPlay");
            titleLabel.setForeground(new Color(0x1A1A1A));
            title.add(titleLabel, BorderLayout.CENTER);
            JButton minimize = new WindowButton(WindowButton.Kind.MINIMIZE);
            minimize.setToolTipText("Minimize");
            minimize.getAccessibleContext().setAccessibleName("Minimize");
            minimize.addActionListener(e -> window.setState(Frame.ICONIFIED));
            JButton fullscreenButton = new WindowButton(WindowButton.Kind.FULLSCREEN);
            fullscreenButton.setToolTipText("Fullscreen (F11)");
            fullscreenButton.getAccessibleContext().setAccessibleName("Fullscreen");
            fullscreenButton.addActionListener(e -> {
                if (state.available()) {
                    setFullscreen(true);
                }
            });
            JButton closeButton = new WindowButton(WindowButton.Kind.CLOSE);
            closeButton.setToolTipText("Close");
            closeButton.getAccessibleContext().setAccessibleName("Close");
            closeButton.addActionListener(e -> {
                closing = true;
                hide(window);
                Runnable action = closeAction;
                if (action != null) {
                    action.run();
                }
            });
            JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            controls.setOpaque(false);
            controls.setCursor(Cursor.getDefaultCursor());
            controls.add(minimize);
            controls.add(fullscreenButton);
            controls.add(closeButton);
            title.add(controls, BorderLayout.EAST);
            grip = new JPanel();
            grip.setOpaque(false);
            grip.setPreferredSize(new Dimension(0, 8));
            drag(window, title, false);
            drag(window, grip, true);
            window.add(title, BorderLayout.NORTH);
            window.add(grip, BorderLayout.SOUTH);
            window.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent e) {
                    if (host != window) {
                        return;
                    }
                    // A sink or the window manager can collapse the frame to 1×1.
                    // That is what makes the sink open a second, windowed picture.
                    enforceScreenBounds();
                    fillAll();
                }
            });
            host = window;
            stage = pane;
            installKeyBindings();
            layoutWindow(state.fullscreen());
        }
        return host;
    }

    /** Flat title-bar button with crisp painted Windows-style glyphs (no font dependency). */
    private static final class WindowButton extends JButton {
        enum Kind { MINIMIZE, FULLSCREEN, CLOSE }

        private final Kind kind;

        WindowButton(Kind kind) {
            this.kind = kind;
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getDefaultCursor());
            setPreferredSize(new Dimension(44, 30));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g2 = (Graphics2D) graphics.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean pressed = getModel().isPressed();
                boolean hover = getModel().isRollover();
                boolean closeActive = kind == Kind.CLOSE && (hover || pressed);
                if (pressed) {
                    g2.setColor(kind == Kind.CLOSE ? new Color(0xC42B1C) : new Color(0xDADADA));
                    g2.fillRect(0, 0, getWidth(), getHeight());
                } else if (hover) {
                    g2.setColor(kind == Kind.CLOSE ? new Color(0xE81123) : new Color(0xE5E5E5));
                    g2.fillRect(0, 0, getWidth(), getHeight());
                }
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                g2.setColor(closeActive ? Color.WHITE : new Color(0x1A1A1A));
                g2.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                switch (kind) {
                    case MINIMIZE -> g2.drawLine(cx - 5, cy, cx + 5, cy);
                    case FULLSCREEN -> g2.drawRect(cx - 5, cy - 4, 10, 8);
                    case CLOSE -> {
                        g2.drawLine(cx - 4, cy - 4, cx + 4, cy + 4);
                        g2.drawLine(cx + 4, cy - 4, cx - 4, cy + 4);
                    }
                }
            } finally {
                g2.dispose();
            }
        }
    }

    private static void drag(JFrame window, JPanel handle, boolean resize) {
        handle.setCursor(Cursor.getPredefinedCursor(resize ? Cursor.SE_RESIZE_CURSOR : Cursor.DEFAULT_CURSOR));
        MouseAdapter mouse = new MouseAdapter() {
            private Point start;
            private Rectangle bounds;

            @Override
            public void mouseClicked(MouseEvent event) {
                if (!resize && event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)
                        && !state.fullscreen() && state.available()) {
                    setFullscreen(true);
                }
            }

            @Override
            public void mousePressed(MouseEvent event) {
                start = event.getLocationOnScreen();
                bounds = window.getBounds();
            }

            @Override
            public void mouseDragged(MouseEvent event) {
                if (start == null || state.fullscreen()) {
                    return;
                }
                int dx = event.getXOnScreen() - start.x;
                int dy = event.getYOnScreen() - start.y;
                if (resize) {
                    window.setSize(Math.max(320, bounds.width + dx), Math.max(200, bounds.height + dy));
                } else {
                    window.setLocation(bounds.x + dx, bounds.y + dy);
                }
            }
        };
        handle.addMouseListener(mouse);
        handle.addMouseMotionListener(mouse);
    }

    /** F11 toggles fullscreen, Esc returns to the windowed picture while the frame has focus. */
    private static void installKeyBindings() {
        if (fullscreenKeys != null) {
            return;
        }
        fullscreenKeys = event -> {
            if (event.getID() != KeyEvent.KEY_RELEASED || host == null
                    || event.getModifiersEx() != 0 || !state.available() || !host.isShowing() || !host.isActive()) {
                return false;
            }
            if (event.getKeyCode() == KeyEvent.VK_F11) {
                setFullscreen(!state.fullscreen());
                return true;
            }
            if (event.getKeyCode() == KeyEvent.VK_ESCAPE && state.fullscreen()) {
                setFullscreen(false);
                return true;
            }
            return false;
        };
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(fullscreenKeys);
    }

    /** Draw under the current picture. Does not raise, hide, or re-enter fullscreen. */
    public static void placeUnder(Component content) {
        onEdt(() -> mount(content, LAYER_UNDER));
    }

    /** Draw as the visible picture. A hold, if up, stays above it. */
    public static void placeFront(Component content) {
        onEdt(() -> {
            mount(content, LAYER_FRONT);
            lowerOthers(content);
        });
    }

    /**
     * Show {@code content} now. Other pictures stay mounted behind it.
     * One EDT pass so the desktop is never exposed between the two pictures.
     */
    public static void cutTo(Component content) {
        onEdt(() -> {
            mount(content, LAYER_FRONT);
            lowerOthers(content);
            clearStill();
            restack();
        });
    }

    /** Cover the frame with the pixels already on screen. */
    public static void holdStill() {
        onEdt(() -> {
            // Desktop capture cannot distinguish occlusion in a movable window.
            if (!state.fullscreen() || !revealed || !host.isActive() || !stage.isShowing()
                    || host.getState() == Frame.ICONIFIED || !stage.getSize().equals(screenBounds().getSize())) {
                return;
            }
            ensureStill();
            if (still.isVisible() && still.image != null) {
                return;
            }
            try {
                Point origin = stage.getLocationOnScreen();
                BufferedImage shot = new Robot(host.getGraphicsConfiguration().getDevice())
                        .createScreenCapture(new Rectangle(origin, stage.getSize()));
                still.image = shot;
                still.setVisible(true);
                fill(still);
                restack();
                still.repaint();
                raiseHold();
            } catch (AWTException | RuntimeException ignored) {
                // No capture device: the live canvas stays as it is.
            }
        });
    }

    public static void releaseStill() {
        onEdt(GstFullscreenWindow::clearStill);
    }

    private static void clearStill() {
        if (still != null) {
            still.setVisible(false);
            if (still.image != null) {
                still.image.flush();
                still.image = null;
            }
            stage.repaint();
        }
    }

    public static void show(JFrame window) {
        onEdt(() -> { if (window == host) revealOnce(); });
    }

    public static void hide(JFrame window) {
        onEdt(() -> {
            if (host == null || window != host) {
                return;
            }
            if (revealed && !state.fullscreen()) {
                windowBounds = host.getBounds();
            }
            setX11Fullscreen(false);
            clearStill();
            revealed = false;
            host.setVisible(false);
            host.setAlwaysOnTop(false);
        });
    }

    public static void close() {
        if (!uiTouched) {
            state = new State(true, true);
            return;
        }
        onEdt(() -> {
            listeners.clear();
            if (host != null) {
                hide(host);
                KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(fullscreenKeys);
                fullscreenKeys = null;
                host.dispose();
                host = null;
                stage = null;
                still = null;
                title = grip = null;
                windowBounds = null;
                revealed = false;
                closing = false;
                x11Fullscreen = false;
            }
            uiTouched = false;
            closing = false;
            closeAction = null;
            state = new State(true, true);
        });
    }

    public static void unmount(Component content) {
        onEdt(() -> {
            if (stage != null && content.getParent() == stage) {
                stage.remove(content);
                stage.repaint();
            }
        });
    }

    public static boolean isFullscreen() {
        return state.fullscreen();
    }

    public static State state() {
        return state;
    }

    public static void addListener(Consumer<Boolean> listener) {
        uiTouched = true;
        onEdt(() -> {
            listeners.add(listener);
            listener.accept(state.fullscreen());
        });
    }

    public static void setAvailable(boolean available) {
        onEdt(() -> publish(new State(available, state.fullscreen())));
    }

    private static void publish(State next) {
        if (state.equals(next)) {
            return;
        }
        state = next;
        for (Consumer<Boolean> listener : List.copyOf(listeners)) {
            try {
                listener.accept(next.fullscreen());
            } catch (RuntimeException e) {
                log.warn("Display listener failed", e);
            }
        }
    }

    public static void setFullscreen(boolean value) {
        onEdt(() -> {
            if (state.fullscreen() == value) {
                return;
            }
            if (revealed) {
                if (value) {
                    windowBounds = host.getBounds();
                }
                try {
                    layoutWindow(value);
                    host.toFront();
                } catch (RuntimeException e) {
                    layoutWindow(state.fullscreen());
                    throw e;
                }
            }
            publish(new State(state.available(), value));
        });
    }

    private static void layoutWindow(boolean fullscreen) {
        clearStill();
        GraphicsConfiguration screen = host.getGraphicsConfiguration();
        Rectangle bounds = screen.getBounds();
        if (!fullscreen) {
            setX11Fullscreen(false);
            Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
            bounds.x += insets.left;
            bounds.y += insets.top;
            bounds.width -= insets.left + insets.right;
            bounds.height -= insets.top + insets.bottom;
            int chrome = title.getPreferredSize().height + grip.getPreferredSize().height;
            Rectangle saved = windowBounds;
            int w = Math.min(bounds.width, saved == null ? PlayerWindowDefaults.WIDTH : saved.width);
            int h = Math.min(bounds.height, saved == null ? PlayerWindowDefaults.HEIGHT + chrome : saved.height);
            int x = saved == null ? bounds.x + (bounds.width - w) / 2 : saved.x;
            int y = saved == null ? bounds.y + (bounds.height - h) / 2 : saved.y;
            bounds.setBounds(Math.clamp(x, bounds.x, bounds.x + bounds.width - w),
                    Math.clamp(y, bounds.y, bounds.y + bounds.height - h), w, h);
        }
        title.setVisible(!fullscreen);
        grip.setVisible(!fullscreen);
        host.setAlwaysOnTop(fullscreen);
        host.setBounds(bounds);
        if (revealed && fullscreen) {
            setX11Fullscreen(true);
        }
        host.validate();
        fillAll();
    }

    public static void onEdt(Runnable action) {
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
            return;
        }
        try {
            SwingUtilities.invokeAndWait(action);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Visible toplevel Swing windows. A sink that opens its own frame shows up here. */
    public static int visibleWindowCount() {
        int count = 0;
        for (Window window : Window.getWindows()) {
            if (window.isVisible()) {
                count++;
            }
        }
        return count;
    }

    public static boolean stageFullscreen() {
        boolean[] result = new boolean[1];
        onEdt(() -> result[0] = state.fullscreen() && revealed && host.getBounds().equals(screenBounds()));
        return result[0];
    }

    private static void lowerOthers(Component front) {
        if (stage == null) {
            return;
        }
        for (Component component : stage.getComponents()) {
            if (component != front && component != still) {
                stage.setLayer(component, LAYER_UNDER);
            }
        }
        restack();
    }

    private static void mount(Component content, int layer) {
        ensureHost();
        if (content.getParent() != stage) {
            if (content.getParent() != null) {
                content.getParent().remove(content);
            }
            stage.add(content, Integer.valueOf(layer));
        } else {
            stage.setLayer(content, layer);
        }
        if (content instanceof Canvas canvas && content != still) {
            canvas.setIgnoreRepaint(true);
        }
        content.setVisible(true);
        revealOnce();
        fill(content);
        if (!content.isDisplayable()) {
            content.addNotify();
        }
        restack();
        stage.revalidate();
        stage.repaint();
        if (still != null && still.isVisible() && content != still) {
            raiseHold();
        }
    }

    public static void raiseHold() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(GstFullscreenWindow::raiseHold);
            return;
        }
        StillCanvas cover = still;
        if (cover == null || !cover.isVisible()) {
            return;
        }
        String os = System.getProperty("os.name", "");
        if (!os.toLowerCase().contains("linux")) {
            return;
        }
        try {
            X11NetWm.raise(cover);
        } catch (Throwable ignored) {
            // The held frame is already in front in the Swing order.
        }
    }

    private static void revealOnce() {
        if (host == null || revealed || closing) {
            return;
        }
        layoutWindow(state.fullscreen());
        host.setState(Frame.NORMAL);
        host.setVisible(true);
        try {
            setX11Fullscreen(state.fullscreen());
            revealed = true;
            enforceScreenBounds();
            fillAll();
        } catch (RuntimeException e) {
            revealed = false;
            host.setVisible(false);
            throw e;
        }
    }

    private static void setX11Fullscreen(boolean enabled) {
        if (x11Fullscreen != enabled && host.isShowing()
                && System.getProperty("os.name", "").toLowerCase().contains("linux")) {
            X11NetWm.setFullscreen(host, enabled);
            x11Fullscreen = enabled;
        }
    }

    private static void enforceScreenBounds() {
        if (!state.fullscreen() || correcting || host == null || !revealed) {
            return;
        }
        // Ignore ordinary resizes. Only a collapse to a few pixels is the
        // failure that makes a sink open its own window.
        if (host.getWidth() >= 64 && host.getHeight() >= 64) {
            return;
        }
        correcting = true;
        try {
            host.setBounds(screenBounds());
        } finally {
            correcting = false;
        }
    }

    private static void ensureStill() {
        if (still == null) {
            still = new StillCanvas();
            stage.add(still, Integer.valueOf(LAYER_HOLD));
        }
        fill(still);
    }

    private static void restack() {
        if (stage == null) {
            return;
        }
        Component[] components = stage.getComponents();
        java.util.Arrays.sort(components, (a, b) -> Integer.compare(stage.getLayer(b), stage.getLayer(a)));
        for (int i = 0; i < components.length; i++) {
            stage.setComponentZOrder(components[i], i);
        }
    }

    private static void fillAll() {
        if (stage == null) {
            return;
        }
        for (Component component : stage.getComponents()) {
            fill(component);
        }
    }

    private static void fill(Component component) {
        if (stage == null) {
            return;
        }
        int width = stage.getWidth();
        int height = stage.getHeight();
        if (width < 2 || height < 2) {
            if (!state.fullscreen() && host != null && host.getWidth() >= 2 && host.getHeight() >= 2) {
                width = host.getWidth();
                height = host.getHeight();
            } else {
                Rectangle bounds = screenBounds();
                width = bounds.width;
                height = bounds.height;
            }
        }
        component.setBounds(0, 0, width, height);
    }

    private static Rectangle screenBounds() {
        return host.getGraphicsConfiguration().getBounds();
    }

    private static final class StillCanvas extends Canvas {
        private Image image;

        private StillCanvas() {
            setBackground(Color.BLACK);
        }

        @Override
        public void update(Graphics graphics) {
            paint(graphics);
        }

        @Override
        public void paint(Graphics graphics) {
            Image frame = image;
            if (frame != null) {
                graphics.drawImage(frame, 0, 0, getWidth(), getHeight(), null);
            } else {
                graphics.setColor(Color.BLACK);
                graphics.fillRect(0, 0, getWidth(), getHeight());
            }
        }
    }

    private GstFullscreenWindow() {
    }
}
