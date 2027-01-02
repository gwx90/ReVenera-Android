import AppKit
import SwiftUI
import UniformTypeIdentifiers

extension LayoutEditing {
    /// AppKit starts a scoped grant for a URL returned by a panel. Keep no bookmark or path.
    @MainActor func importLayout() {
        guard canEdit, let window = NSApp.keyWindow else { return }
        let panel = NSOpenPanel()
        #if DEBUG
        if ReaderReview.enabled { ReaderReview.panel = panel }
        #endif
        panel.title = "导入首页布局"
        panel.message = "请选择 ReVenera 导出的布局文件。确认保存后才会更改首页。"
        panel.allowedContentTypes = [.json]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        let revision = store.current.revision
        choosingFile = true
        panel.beginSheetModal(for: window) { response in
            self.choosingFile = false
            guard response == .OK, let url = panel.url else { return }
            defer { url.stopAccessingSecurityScopedResource() }
            do {
                guard self.store.current.revision == revision else { throw MacLayoutError.conflict }
                try self.preview(MacLayoutStore.readDocument(url))
            } catch { self.problem = error.localizedDescription }
        }
    }

    @MainActor func exportLayout() {
        guard !busy, let window = NSApp.keyWindow else { return }
        let panel = NSSavePanel()
        panel.title = "导出首页布局"
        panel.nameFieldStringValue = "ReVenera 首页布局.json"
        panel.allowedContentTypes = [.json]
        panel.canCreateDirectories = true
        let layout = store.current
        choosingFile = true
        panel.beginSheetModal(for: window) { response in
            self.choosingFile = false
            guard response == .OK, let url = panel.url else { return }
            defer { url.stopAccessingSecurityScopedResource() }
            do { try layout.encoded().write(to: url, options: .atomic) }
            catch { self.problem = error.localizedDescription }
        }
    }
}

struct LayoutEditor: View {
    let shelf: any LayoutEditing
    let names: [String: String]
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: Space.inset) {
            Text("编辑首页布局").font(ReadingFont.heading).accessibilityAddTraits(.isHeader)
            Text("勾选要显示的模块，用箭头调整顺序。保存后，所有窗口都会使用这个布局。")
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            if let personal = shelf as? PersonalEditor {
                ModuleForm(layout: Binding(get: { personal.draft?.modules ?? personal.store.current.modules },
                                           set: { personal.draft?.configure($0) }),
                           current: { personal.store.current.modules })
                    .frame(height: 372)
            } else if let draft = shelf.draft {
                VStack(spacing: Space.item) {
                    ForEach(draft.order, id: \.self) { id in
                        row(id, draft)
                    }
                }
                .padding(Space.inset)
                .readingSurface()
            }
            if shelf.isStale || shelf.editorProblem != nil {
                VStack(alignment: .leading, spacing: Space.related) {
                    Label(shelf.isStale ? "另一个窗口已保存新布局。重新载入会放弃本次修改。" :
                        (shelf.editorProblem ?? "无法保存布局。"), systemImage: "exclamationmark.triangle")
                        .fixedSize(horizontal: false, vertical: true)
                    Button("重新载入布局") { shelf.reload() }
                }
                .accessibilityIdentifier("layout.conflict")
            }
            HStack(spacing: Space.related) {
                if !(shelf is PersonalEditor) { Button("恢复默认") { shelf.draft?.reset() } }
                Spacer()
                Button("取消") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("保存") { shelf.save() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(shelf.isStale || shelf.draft == nil)
                    .accessibilityIdentifier("layout.save")
            }
        }
        .padding(Space.section)
        .frame(width: 448)
    }

    private func row(_ id: String, _ draft: MacLayoutDraft) -> some View {
        let name = names[id] ?? id
        return HStack(spacing: Space.related) {
            Toggle(name, isOn: Binding(get: { !draft.hidden.contains(id) }, set: {
                shelf.draft?.setHidden(!$0, for: id)
            }))
            .toggleStyle(.checkbox)
            .accessibilityIdentifier("layout.visible.\(id)")
            Spacer()
            ForEach([-1, 1], id: \.self) { offset in
                let title = (offset < 0 ? "上移" : "下移") + name
                Button {
                    shelf.draft?.move(id, by: offset)
                } label: {
                    Image(systemName: offset < 0 ? "chevron.up" : "chevron.down")
                }
                .disabled((offset < 0 ? draft.order.first : draft.order.last) == id)
                .accessibilityLabel(Text(title))
                .help(title)
            }
        }
    }
}
