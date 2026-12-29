package mihon.app.shizuku;

interface IShellInterface {
    void install(in AssetFileDescriptor apk, in IntentSender intentSender) = 1;

    // Returns 0 when pm reports Success, otherwise a non-zero failure code.
    int uninstall(String packageName) = 2;

    void destroy() = 16777114;
}
