import OpdCode
import SwiftUI

@main
struct CodeApp: App {
    @UIApplicationDelegateAdaptor(Start.self) private var start
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup { Screens().ignoresSafeArea() }
            .onChange(of: phase) { now in Main.shared.visible(now: now != .background) }
    }
}

final class Start: NSObject, UIApplicationDelegate {
    func application(_: UIApplication, didFinishLaunchingWithOptions _: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let files = FileManager.default
        let kept = files.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-reset") { try? files.removeItem(at: kept) }
        #endif
        try? files.createDirectory(at: kept, withIntermediateDirectories: true)
        // As on Android, projects and sealed keys stay out of backups; a project leaves the phone when the person shares it.
        var folder = kept, values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        Main.shared.start()
        return true
    }
}

/// The Android app's own screens, drawn by Compose.
private struct Screens: UIViewControllerRepresentable {
    func makeUIViewController(context _: Context) -> UIViewController { Main.shared.screen() }
    func updateUIViewController(_: UIViewController, context _: Context) {}
}
