import SwiftUI

/// Точка входа минимального iOS-клиента. Ядро и мост к нему живут в
/// `CoreDriver`, экраны — в `Views.swift`; хранилище текста — `ChatStore`.
@main
struct APUIOSApp: App {
    @StateObject private var store = ChatStore()

    var body: some Scene {
        WindowGroup {
            RootView(store: store)
        }
    }
}
