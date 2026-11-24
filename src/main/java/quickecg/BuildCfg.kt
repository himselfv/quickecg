package quickecg

object BuildCfg {
    const val PACKAGE_NAME = "quickecg"

    //See also: build.gradle.kts/android:namespace
    //Package name to generate R.resources in. Can be anything, but normally it's the main package name.

    //See also: build.gradle.kts/applicationId
    //Has to be world-unique but otherwise doesn't have to match anything.

    //All intent names inherit from this:
    //See also: AndroidManifest.xml/intent_filter
    const val INTENT_BASE = PACKAGE_NAME

    //User-facing name of the app. Also see in various manifests.
    //See also: res/values/strings.xml::app_name
    const val USER_TITLE = "Quick ECG"

    //Tags inherit from this unless they know better.
    const val TAG = "QuickECG"

    const val VERSION = "1.0.0"

    //See also: settings.gradle.kts/rootProjectName

    /** Disclaimer printed on every page: exported PDFs travel without the app's warnings. */
    const val DISCLAIMER_FOOTER_TEXT = "Not a medical device. Produced by unofficial, unvalidated hobby software " +
      "(${BuildCfg.USER_TITLE}). The trace may be inaccurate. Not for diagnosis or medical decisions."
    //See also: Warning in README.
    //See also: DisclaimerDialog.kt
}
