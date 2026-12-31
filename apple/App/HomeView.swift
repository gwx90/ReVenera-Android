import SwiftUI

struct HomeView: View {
    @Binding var session: HomeSession
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var choosing = false
    @State private var failed = false

    var body: some View {
        NavigationStack {
            GeometryReader { space in
                ScrollView {
                    modules(wide: space.size.width >= 740 && typeSize <= .xxLarge)
                        .frame(maxWidth: 980)
                        .padding(.horizontal, space.size.width >= 740 ? 28 : 16)
                        .padding(.vertical, 18)
                        .frame(maxWidth: .infinity)
                }
                .id(session.scenarioID)
                .background(Color(uiColor: .systemGroupedBackground))
            }
            .navigationTitle("首页")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    HStack(spacing: 8) {
                        Image(decorative: "logo").renderingMode(.original)
                            .resizable().frame(width: 30, height: 30)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                        if !typeSize.isAccessibilitySize {
                            Text("ReVenera").font(.headline)
                        }
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("ReVenera")
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button { choosing = true } label: {
                        Label("切换场景", systemImage: "slider.horizontal.3")
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .accessibilityIdentifier("scene-picker")
                }
            }
            .navigationDestination(isPresented: Binding(
                get: { session.destination != nil },
                set: { if !$0 { session.close() } }
            )) {
                if let destination = session.destination {
                    BookView(destination: destination)
                }
            }
        }
        .sheet(isPresented: $choosing) { picker }
        .alert("当前场景中无法打开此内容", isPresented: $failed) {
            Button("知道了", role: .cancel) {}
        }
    }

    @ViewBuilder
    private func modules(wide: Bool) -> some View {
        VStack(alignment: .leading, spacing: 24) {
            if session.scenarioID != "home",
               let scene = session.library.scenarios.first(where: { $0.id == session.scenarioID }) {
                Button { choosing = true } label: {
                    Label(scene.label, systemImage: "slider.horizontal.3")
                        .font(.headline).frame(minHeight: 44)
                }
            }
            // The C1 layout places its two weekly modules next to each other in display order.
            if wide, session.panels.count == 3, session.panels.first?.component == "ContinueReading" {
                module(session.panels[0])
                HStack(alignment: .top, spacing: 24) {
                    ForEach(session.panels.dropFirst()) { module($0) }
                }
            } else {
                ForEach(session.panels) { module($0) }
            }
        }
    }

    private func module(_ panel: Panel) -> some View {
        HomePanel(panel: panel) { book in
            do {
                try session.open(instanceId: panel.id, sourceKey: book.sourceKey, comicId: book.comicId)
            } catch {
                failed = true
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var picker: some View {
        NavigationStack {
            List(session.library.scenarios) { scenario in
                Button {
                    choosing = false
                    do { try session.select(scenario.id) }
                    catch { failed = true }
                } label: {
                    HStack {
                        Text(scenario.label).foregroundColor(.primary)
                        Spacer()
                        if scenario.id == session.scenarioID {
                            Image(systemName: "checkmark")
                        }
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .accessibilityIdentifier("scenario.\(scenario.id)")
                .accessibilityAddTraits(scenario.id == session.scenarioID ? .isSelected : [])
            }
            .navigationTitle("内置场景")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { choosing = false }
                }
            }
        }
    }
}
