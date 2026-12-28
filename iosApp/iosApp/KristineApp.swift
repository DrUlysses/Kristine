import Shared
import SwiftUI

@main
struct KristineApp: App {
    init() {
        IosAppKt.startKristine()
    }

    var body: some Scene {
        WindowGroup {
            // Compose keeps away from the notch and the keyboard itself
            MainView()
                .ignoresSafeArea()
        }
    }
}

struct MainView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        IosAppKt.mainViewController()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
