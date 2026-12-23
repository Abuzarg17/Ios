import SwiftUI

/**
 The sample screens of the tools and My files: `-PJScreen tools`, `files`, `files-grid`, `doc`,
 `ask`, `tool-merge` and the like. A new tool that needs more than a document adds its screens to [home].
 */
@MainActor
enum DemoTools {
    nonisolated static func inFiles(_ screen: String) -> Bool { screen.hasPrefix("files") || screen.hasPrefix("lock-") || screen.hasPrefix("doc-") }

    /// The first screens of an app without documents stay as they are.
    static var withFiles: Bool { DemoMode.screen != "home-new" }

    private static func file(_ name: String) -> Doc? { Library.shared.tree.docs.first { $0.name == name } }

    /// What is open on Home.
    static var home: [Route] {
        guard let screen = DemoMode.screen else { return [] }
        switch screen {
        case _ where screen.hasPrefix("passport-"): return [.passportPhoto]
        case _ where DocScanDemo.opensFromHome: return [.docScan]
        case _ where DemoMode.scanMode != nil: return [DemoMode.scanMode == .copy ? .tool(ToolStart(tool: .copy)) : .printerScan]
        case "tools": return [.allTools(.scan)]
        case "tools-ai": return [.allTools(.ai)]
        case "eco", "eco-share": return [.eco]
        case "paper-tip", "paper-tip-new": return [.paperTip]
        case "ask", "ask-chat": return [.tool(ToolStart(tool: .ask, files: screen == "ask-chat" ? file("Rental agreement").map { [ToolFile($0)] } ?? [] : []))]
        case "ask-task": return [.tool(ToolStart(tool: .ask, part: .summarise, files: file("Rental agreement").map { [ToolFile($0)] } ?? []))]
        default:
            // `tool-merge` and the like: a tool with a document it can work on; `tool-edit-addText`: one of its parts.
            let words = screen.split(separator: "-")
            guard words.count >= 2, words[0] == "tool", let tool = Tool(rawValue: String(words[1])) else { return [] }
            let docs = tool == .merge ? ["Rental agreement", "Garden plan"] : [tool.takes.contains(.pdf) ? "Rental agreement" : "Market"]
            let part = words.count > 2 ? Shortcut(rawValue: String(words[2])) : nil
            // `tool-idCard-new`: a tool as it opens, without a document.
            if words.last == "new" { return [.tool(ToolStart(tool: tool, part: part))] }
            return [.tool(ToolStart(tool: tool, part: part, files: docs.compactMap(file).map { ToolFile($0) }))]
        }
    }

    /// What is open on the Files tab.
    static var files: [Route] {
        switch DemoMode.screen {
        case "doc-pdf", "doc-reminder", "doc-reminder-refused", "doc-date": file("Rental agreement").map { [.doc($0.id)] } ?? []
        case "doc-word": file("Letter to the school").map { [.doc($0.id)] } ?? []
        case "doc-picture": file("Market").map { [.doc($0.id)] } ?? []
        case "files-safe": [.folder(LibraryStore.safe)]
        case "files-folder": file("Bills").map { [.folder($0.id)] } ?? []
        default: []
        }
    }
}
