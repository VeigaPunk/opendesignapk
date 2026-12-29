import OpdStudio
import SwiftUI

@main
struct StudioApp: App {
    @UIApplicationDelegateAdaptor(Start.self) private var start

    var body: some Scene {
        WindowGroup { Screens().ignoresSafeArea().onOpenURL(perform: arrive) }
    }

    /// A pairing link, or a file from another app, which is copied because its owner lends it only for a moment.
    private func arrive(_ url: URL) {
        guard url.isFileURL else { return Main.shared.open(address: url.absoluteString) }
        let lent = url.startAccessingSecurityScopedResource()
        defer { if lent { url.stopAccessingSecurityScopedResource() } }
        let files = FileManager.default
        let folder = files.temporaryDirectory.appendingPathComponent("opened-" + UUID().uuidString), copy = folder.appendingPathComponent(url.lastPathComponent)
        try? files.createDirectory(at: folder, withIntermediateDirectories: true)
        guard (try? files.copyItem(at: url, to: copy)) != nil else { return }
        Main.shared.open(address: copy.absoluteString)
    }
}

final class Start: NSObject, UIApplicationDelegate {
    func application(_: UIApplication, didFinishLaunchingWithOptions _: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let files = FileManager.default
        let kept = files.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        var pretendCloud: String?
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-reset") { try? files.removeItem(at: kept) }
        pretendCloud = UserDefaults.standard.string(forKey: "cloud")
        #endif
        try? files.createDirectory(at: kept, withIntermediateDirectories: true)
        // As on Android, sealed keys and what was made stay out of backups.
        var folder = kept, values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        Main.shared.start(pretendCloud: pretendCloud)
        return true
    }
}

/// The Android app's own screens, drawn by Compose.
private struct Screens: UIViewControllerRepresentable {
    func makeUIViewController(context _: Context) -> UIViewController { Main.shared.screen() }
    func updateUIViewController(_: UIViewController, context _: Context) {}
}
