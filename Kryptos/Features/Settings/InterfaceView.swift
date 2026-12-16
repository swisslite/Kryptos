import SwiftUI

struct InterfaceView: View {
    @EnvironmentObject private var settings: AppSettings

    var body: some View {
        List {
            Section {
                Picker("Theme", selection: $settings.uiTheme) {
                    Text("Automatic").tag("auto")
                    Text("Light").tag("light")
                    Text("Dark").tag("dark")
                }
                Picker("App language", selection: $settings.uiLanguage) {
                    Text("Automatic").tag("auto")
                    Text(verbatim: "Deutsch").tag("de")
                    Text(verbatim: "English").tag("en")
                    Text(verbatim: "Español").tag("es")
                    Text(verbatim: "Português (Brasil)").tag("pt")
                    Text(verbatim: "Русский").tag("ru")
                    Text(verbatim: "فارسی").tag("fa")
                    Text(verbatim: "中文").tag("zh-Hans")
                }
            } header: {
                Text("Appearance")
            }

            if settings.uiLanguage != AppLanguage.launchLanguage {
                Section {
                    Button {
                        exit(0)
                    } label: {
                        Label("Close Kryptos to apply", systemImage: "arrow.clockwise")
                    }
                }
            }

            Section {
                ForEach(AppTab.allCases.filter(\.canHide)) { tab in
                    Toggle(isOn: Binding(
                        get: { !settings.hiddenTabs.contains(tab) },
                        set: { settings.setTab(tab, visible: $0) },
                    )) {
                        Label(tab.title, systemImage: tab.icon)
                    }
                    .disabled(!settings.hiddenTabs.contains(tab) && settings.hideableOn <= 1)
                }
            } header: {
                Text("Tab bar")
            }
        }
        .navigationTitle("Interface")
        .navigationBarTitleDisplayMode(.inline)
    }
}
