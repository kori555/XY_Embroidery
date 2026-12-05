package stick.server;

import stick.testkit.Check;

public class OsTest {

    public void testDefaultBrowserPrefersHttps() {
        String json = "{\"LSHandlers\":["
                + "{\"LSHandlerContentType\":\"public.html\",\"LSHandlerRoleAll\":\"com.apple.safari\"},"
                + "{\"LSHandlerURLScheme\":\"http\",\"LSHandlerRoleAll\":\"com.google.chrome\"},"
                + "{\"LSHandlerURLScheme\":\"https\",\"LSHandlerRoleAll\":\"com.brave.browser\"}]}";
        Check.equal("com.brave.browser", Os.defaultBrowserFromHandlers(json), "https entscheidet");
    }

    public void testDefaultBrowserFallsBackToHttp() {
        String json = "{\"LSHandlers\":[{\"LSHandlerURLScheme\":\"http\",\"LSHandlerRoleAll\":\"org.mozilla.firefox\"}]}";
        Check.equal("org.mozilla.firefox", Os.defaultBrowserFromHandlers(json), "sonst http");
    }

    public void testNoHandlerMeansSystemDefault() {
        Check.isTrue(Os.defaultBrowserFromHandlers("{\"LSHandlers\":[]}") == null, "keine Zuordnung");
        Check.isTrue(Os.defaultBrowserFromHandlers("kein json") == null, "kaputte Datei");
        Check.isTrue(Os.defaultBrowserFromHandlers("[1,2]") == null, "falsche Form");
    }
}
