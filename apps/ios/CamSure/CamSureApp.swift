import SwiftUI
import UIKit

@main
struct CamSureApp: App {
    init() {
        UIApplication.shared.isIdleTimerDisabled = true
    }

    var body: some Scene {
        WindowGroup {
            MainView()
        }
    }
}
