package dev.glassworks.engine.gecko;

import android.content.Context;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoPreferenceController;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Robolectric shadows for the GeckoView calls the app makes. Gecko itself never starts: each call is
 * written to {@link #events} as a line, so a test can compare what the app asked Gecko to do.
 * Sessions are numbered in the order they open (s1, s2, …).
 */
public final class GeckoShadows {
    private GeckoShadows() {}

    public static final List<String> events = new ArrayList<>();
    public static final List<GeckoSession> sessions = new ArrayList<>();
    public static GeckoRuntimeSettings runtimeSettings;
    /** The newest session's, or null until the app has set it: what a page says before that reaches nobody, and not the last page. */
    public static WebExtension.MessageDelegate messageDelegate;
    /** The content permissions Gecko has saved, for {@link ShadowStorageController}. */
    public static final List<GeckoSession.PermissionDelegate.ContentPermission> savedPermissions = new ArrayList<>();
    /** What the app set them to: "uri permission value". */
    public static final List<String> permissionsSet = new ArrayList<>();
    /** Reads of {@link #savedPermissions} fail while this is above 0, one read each. */
    public static int permissionReadsFailing;
    /**
     * What {@link GeckoView#capturePixels()} answers: {@code "picture"} (a small bitmap), {@code "fail"} (an
     * exception) or {@code "never"} (a result that never completes).
     */
    public static String capture = "picture";
    /** The pictures asked for, and each one given ({@code "picture"}), in order. */
    public static int captures;
    public static final List<android.graphics.Bitmap> captured = new ArrayList<>();

    /**
     * When true, {@code ensureBuiltIn} answers with an extension Gecko has installed but not started (an empty
     * baseUrl, #1890), and {@code installBuiltIn} answers with {@link #install}, which the test completes.
     */
    public static boolean helperNotRunning;
    public static GeckoResult<WebExtension> install;
    /**
     * When true, {@code ensureBuiltIn} finds no helper, or an older one, and installs the app's: it answers with
     * {@link #ensured}, which {@link #helperInstalled} completes as Gecko does.
     */
    public static boolean helperOutdated;
    private static GeckoResult<WebExtension> ensured;
    private static WebExtensionController.AddonManagerDelegate addons;
    private static String ensuredId;

    /** Gecko's list of secure hosts as it goes by it now, and one in its profile, which counts for more ({@link ShadowPreferences}). */
    public static String secureHosts = "";
    public static String secureHostsInProfile;
    /** How it answers a change of them: {@code "ok"}, {@code "fail"} (an exception) or {@code "never"}. */
    public static String prefAnswer = "ok";

    private static GeckoRuntime runtime;

    public static void reset() {
        events.clear();
        sessions.clear();
        runtimeSettings = null;
        messageDelegate = null;
        savedPermissions.clear();
        permissionsSet.clear();
        permissionReadsFailing = 0;
        capture = "picture";
        captures = 0;
        captured.clear();
        helperNotRunning = false;
        install = null;
        helperOutdated = false;
        ensured = null;
        addons = null;
        ensuredId = null;
        secureHosts = "";
        secureHostsInProfile = null;
        prefAnswer = "ok";
        runtime = null;
        setStatic(GeckoRuntime.class, "sRuntime", null);
    }

    static String name(GeckoSession s) {
        int i = sessions.indexOf(s);
        return i < 0 ? "s?" : "s" + (i + 1);
    }

    /** An instance made without running a constructor, for GeckoView types the app only passes along. */
    @SuppressWarnings("unchecked")
    public static <T> T allocate(Class<T> c) {
        try {
            Class<?> u = Class.forName("sun.misc.Unsafe");
            Field f = u.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (T) u.getMethod("allocateInstance", Class.class).invoke(f.get(null), c);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void setStatic(Class<?> owner, String field, Object value) {
        try {
            Field f = owner.getDeclaredField(field);
            f.setAccessible(true);
            f.set(null, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sets a (final) instance field declared on {@code owner}. */
    public static void setField(Object target, Class<?> owner, String field, Object value) {
        try {
            Field f = owner.getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Implements(GeckoRuntime.class)
    public static class ShadowRuntime {
        @Implementation
        protected static GeckoRuntime create(Context context, GeckoRuntimeSettings settings) {
            if (runtime != null) throw new IllegalStateException("Only one GeckoRuntime instance is allowed");
            events.add("runtime.create");
            runtimeSettings = settings;
            runtime = org.robolectric.util.ReflectionHelpers.callConstructor(GeckoRuntime.class);
            return runtime;
        }
    }

    /**
     * Gecko's prefs while it runs, for the one the app changes. A user value would go into the profile and outlive the
     * app's own list (#1878), so setting one fails the test.
     */
    @Implements(GeckoPreferenceController.class)
    public static class ShadowPreferences {
        @Implementation
        protected static GeckoResult<Void> setGeckoPref(String pref, String value, int branch) {
            if (branch != GeckoPreferenceController.PREF_BRANCH_DEFAULT) throw new AssertionError("a user value for " + pref + " stays in Gecko's profile");
            events.add("pref " + pref + "=" + value);
            if (prefAnswer.equals("never")) return new GeckoResult<>();
            if (prefAnswer.equals("fail")) return GeckoResult.fromException(new IllegalStateException("made up"));
            secureHosts = value;
            return GeckoResult.fromValue(null);
        }

        @Implementation
        protected static GeckoResult<GeckoPreferenceController.GeckoPreference<?>> getGeckoPref(String pref) {
            GeckoPreferenceController.GeckoPreference<?> p = allocate(GeckoPreferenceController.GeckoPreference.class);
            setField(p, GeckoPreferenceController.GeckoPreference.class, "pref", pref);
            setField(p, GeckoPreferenceController.GeckoPreference.class, "defaultValue", secureHosts);
            setField(p, GeckoPreferenceController.GeckoPreference.class, "userValue", secureHostsInProfile);
            return GeckoResult.fromValue(p);
        }

        @Implementation
        protected static GeckoResult<Void> clearGeckoUserPref(String pref) {
            events.add("pref.clear " + pref);
            secureHostsInProfile = null;
            return GeckoResult.fromValue(null);
        }
    }

    /** Gecko's saved content permissions: {@link #savedPermissions}, and what the app sets in {@link #permissionsSet}. */
    @Implements(StorageController.class)
    public static class ShadowStorageController {
        @Implementation
        protected GeckoResult<List<GeckoSession.PermissionDelegate.ContentPermission>> getAllPermissions() {
            if (permissionReadsFailing > 0) {
                permissionReadsFailing--;
                events.add("permissions.read failed");
                return GeckoResult.fromException(new IllegalStateException("no profile yet"));
            }
            events.add("permissions.read");
            return GeckoResult.fromValue(new ArrayList<>(savedPermissions));
        }

        @Implementation
        protected void setPermission(GeckoSession.PermissionDelegate.ContentPermission perm, int value) {
            permissionsSet.add(perm.uri + " " + perm.permission + " " + value);
        }

        @Implementation
        protected void clearDataForSessionContext(String context) { events.add("storage.clear " + context); }
    }

    @Implements(WebExtensionController.class)
    public static class ShadowExtensionController {
        @Implementation
        protected GeckoResult<WebExtension> ensureBuiltIn(String uri, String id) {
            events.add("extension " + uri + " " + id);
            ensuredId = id;
            if (helperOutdated) {
                ensured = new GeckoResult<>();
                return ensured;
            }
            return GeckoResult.fromValue(helperNotRunning ? extension("") : allocate(WebExtension.class));
        }

        @Implementation
        protected GeckoResult<WebExtension> installBuiltIn(String uri) {
            events.add("extension.install " + uri);
            install = new GeckoResult<>();
            return install;
        }

        @Implementation
        protected void setAddonManagerDelegate(WebExtensionController.AddonManagerDelegate delegate) { addons = delegate; }
    }

    @Implements(WebExtension.SessionController.class)
    public static class ShadowSessionController {
        @Implementation
        protected void setMessageDelegate(WebExtension ext, WebExtension.MessageDelegate delegate, String nativeApp) {
            events.add("messageDelegate " + nativeApp);
            messageDelegate = delegate;
        }
    }

    @Implements(GeckoSession.class)
    public static class ShadowSession {
        @RealObject GeckoSession real;
        private boolean open;

        @Implementation
        protected void open(GeckoRuntime r) {
            sessions.add(real);
            messageDelegate = null;
            open = true;
            events.add(name(real) + ".open");
        }

        @Implementation
        protected boolean isOpen() { return open; }

        @Implementation
        protected void close() {
            open = false;
            events.add(name(real) + ".close");
        }

        @Implementation
        protected void loadUri(String uri) { events.add(name(real) + ".load " + uri); }

        @Implementation
        protected void reload() { events.add(name(real) + ".reload"); }

        @Implementation
        protected void goBack() { events.add(name(real) + ".goBack"); }

        @Implementation
        protected void exitFullScreen() { events.add(name(real) + ".exitFullScreen"); }

        @Implementation
        protected void setActive(boolean active) { events.add(name(real) + ".active " + active); }
    }

    @Implements(GeckoView.class)
    public static class ShadowView extends org.robolectric.shadows.ShadowViewGroup {
        private GeckoSession session;

        @Implementation
        protected void setSession(GeckoSession s) {
            session = s;
            events.add("view.setSession " + name(s));
        }

        @Implementation
        protected GeckoSession releaseSession() {
            GeckoSession s = session;
            session = null;
            events.add("view.releaseSession");
            return s;
        }

        @Implementation
        protected GeckoSession getSession() { return session; }

        /** Gecko's connection to the keyboard. What it's given goes nowhere. */
        @Implementation
        protected android.view.inputmethod.InputConnection onCreateInputConnection(android.view.inputmethod.EditorInfo attrs) {
            return new android.view.inputmethod.BaseInputConnection(realView, false);
        }

        @Implementation
        protected GeckoResult<android.graphics.Bitmap> capturePixels() {
            captures++;
            switch (capture) {
                case "fail": return GeckoResult.fromException(new IllegalStateException("no compositor in the test"));
                case "never": return new GeckoResult<>();
                default:
                    android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(16, 8, android.graphics.Bitmap.Config.ARGB_8888);
                    captured.add(b);
                    return GeckoResult.fromValue(b);
            }
        }

        @Implementation
        protected void coverUntilFirstPaint(int color) {
            events.add(String.format("view.cover #%08x", color));
        }
    }

    /** Gecko installed the helper it was asked for: the add-on manager's word first, then {@code ensureBuiltIn}'s answer. */
    public static void helperInstalled() {
        WebExtension ext = extension("moz-extension://helper/");
        setField(ext, WebExtension.class, "id", ensuredId);
        addons.onInstalling(ext);
        addons.onInstalled(ext);
        ensured.complete(ext);
    }

    /** Another add-on is installed. */
    public static void otherInstalled() {
        WebExtension ext = extension("moz-extension://other/");
        setField(ext, WebExtension.class, "id", "other@example.com");
        addons.onInstalled(ext);
    }

    /** An extension whose metadata has [baseUrl]: empty when Gecko has no running policy for it. */
    public static WebExtension extension(String baseUrl) {
        WebExtension.MetaData meta = allocate(WebExtension.MetaData.class);
        setField(meta, WebExtension.MetaData.class, "baseUrl", baseUrl);
        WebExtension ext = allocate(WebExtension.class);
        setField(ext, WebExtension.class, "metaData", meta);
        return ext;
    }

    /** The sender of a port: a page URL, top level or a frame. */
    public static WebExtension.MessageSender sender(String url, boolean topLevel) {
        WebExtension.MessageSender s = allocate(WebExtension.MessageSender.class);
        setField(s, WebExtension.MessageSender.class, "url", url);
        setField(s, WebExtension.MessageSender.class, "isTopLevel", topLevel);
        return s;
    }

    /** A native port as content.js opens it, which records what the app posts to it. */
    public static class FakePort extends WebExtension.Port {
        public final List<JSONObject> posted = new ArrayList<>();
        public WebExtension.PortDelegate delegate;

        public FakePort(String url, boolean topLevel) {
            super();
            setField(this, WebExtension.Port.class, "sender", sender(url, topLevel));
        }

        @Override
        public void postMessage(JSONObject message) {
            try {
                posted.add(new JSONObject(message.toString()));
            } catch (org.json.JSONException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void setDelegate(WebExtension.PortDelegate d) { delegate = d; }
    }
}
