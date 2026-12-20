package cn.yingying.tv;

/** UI-thread state only. Holds neither the device code nor account information. */
final class GrantScreen {
    private boolean qr, browser, away;

    void show(boolean touch,boolean hasImage){qr=touch&&hasImage;}
    void browser(boolean leaving){browser=leaving;}
    boolean canCapture(boolean foreground){return foreground&&qr;}
    boolean away(){return away;}

    // The user may leave via Recents to scan a screenshot instead of tapping the browser button.
    void pause(){away=qr||browser;}
    void resume(){away=false;browser=false;}
    boolean hide(){
        boolean hadImage=qr;
        qr=false;
        browser=false;
        // Do not reset 'away' if approval finished while the scanner had focus.
        // onRestart must keep that result even when the user opted out of saving it.
        return hadImage;
    }
}
