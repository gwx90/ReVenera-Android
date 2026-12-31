import SwiftUI

struct HomeView: View {
    @Binding var session: HomeSession
    @State private var choosing = false
    @State private var failed = false

    var body: some View {
        NavigationStack {
            // Keep the scroll viewport clear of the control at every scroll offset and text size.
            VStack(spacing: 0) {
                ReadingPage { layout in
                    modules(layout)
                }
                .id(session.scenarioID)
                SceneControl(scenario: session.library.scenarios.first { $0.id == session.scenarioID }) {
                    choosing = true
                }
                .padding(.horizontal, Space.inset)
                .padding(.vertical, Space.related)
            }
            .background(ReadingColors.page)
            .navigationTitle("ReVenera")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: Binding(
                get: { session.destination != nil },
                set: { if !$0 { session.close() } }
            )) {
                if let destination = session.destination {
                    BookView(destination: destination)
                }
            }
        }
        .sheet(isPresented: $choosing) {
            SceneList(scenarios: session.library.scenarios, selected: session.scenarioID) { id in
                choosing = false
                do { try session.select(id) }
                catch { failed = true }
            }
        }
        .alert("当前场景中无法打开此内容", isPresented: $failed) {
            Button("知道了", role: .cancel) {}
        }
    }

    private func modules(_ layout: ReadingLayout) -> some View {
        let panels = session.panels
        // Only pair adjacent charts, leaving the resolved module order intact.
        let paired = layout.canPair && panels.count >= 2 && panels.suffix(2).allSatisfy { $0.sourceKey != nil }
        return VStack(alignment: .leading, spacing: Space.section) {
            ForEach(panels.dropLast(paired ? 2 : 0)) { panel in
                module(panel, layout, paired: false)
            }
            if paired {
                HStack(alignment: .top, spacing: Space.section) {
                    ForEach(panels.suffix(2)) { panel in
                        module(panel, layout, paired: true)
                    }
                }
            }
        }
    }

    private func module(_ panel: Panel, _ layout: ReadingLayout, paired: Bool) -> some View {
        HomePanel(panel: panel, layout: layout, paired: paired) { book in
            do {
                try session.open(instanceId: panel.id, sourceKey: book.sourceKey, comicId: book.comicId)
            } catch {
                failed = true
            }
        }
        .frame(width: layout.panelWidth(paired: paired), alignment: .leading)
    }
}

/// A single navigation control floats above the shelf. Paper surfaces never receive glass.
private struct SceneControl: View {
    let scenario: Scenario?
    let present: () -> Void
    @Environment(\.opaqueControls) private var opaque

    private var title: String {
        guard let scenario, scenario.id != "home" else { return "切换场景" }
        return scenario.label
    }

    var body: some View {
        control
            .accessibilityLabel("切换场景")
            .accessibilityValue(Text(scenario?.label ?? ""))
            .accessibilityIdentifier("scene-picker")
    }

    private var button: some View {
        Button(action: present) {
            HStack(spacing: Space.related) {
                Image(systemName: "square.grid.2x2")
                ViewThatFits(in: .horizontal) {
                    Text(title).fixedSize()
                    Text("场景").fixedSize()
                    EmptyView()
                }
                Image(systemName: "chevron.up.chevron.down").font(ReadingFont.note.bold())
            }
            .font(ReadingFont.title)
            .foregroundStyle(.primary)
            .padding(.horizontal, Space.inset)
            .frame(minWidth: Metric.target, minHeight: Metric.target)
            .contentShape(Capsule())
        }
        .buttonBorderShape(.capsule)
    }

    @ViewBuilder private var control: some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), !opaque {
            button.buttonStyle(.glass)
        } else {
            solidButton
        }
        #else
        solidButton
        #endif
    }

    private var solidButton: some View {
        button.buttonStyle(.plain)
            .background(Color(uiColor: .secondarySystemGroupedBackground), in: Capsule())
            .overlay { Capsule().strokeBorder(.primary).allowsHitTesting(false) }
    }
}

private struct SceneList: View {
    let scenarios: [Scenario]
    let selected: String
    let select: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.readingColors) private var colors

    var body: some View {
        NavigationStack {
            List(scenarios) { scenario in
                Button { select(scenario.id) } label: {
                    HStack(spacing: Space.item) {
                        Text(scenario.label)
                            .font(ReadingFont.body)
                            // A list button's inherited tint has insufficient contrast on a dark sheet.
                            .foregroundStyle(Color(uiColor: .label))
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 0)
                        if scenario.id == selected {
                            Image(systemName: "checkmark")
                                .font(ReadingFont.title)
                                .foregroundStyle(colors.accent)
                                .accessibilityHidden(true)
                        }
                    }
                    .frame(minHeight: Metric.target)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("scenario.\(scenario.id)")
                .accessibilityAddTraits(scenario.id == selected ? .isSelected : [])
            }
            .listStyle(.insetGrouped)
            .navigationTitle("内置场景")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
        .presentationDragIndicator(.visible)
    }
}
