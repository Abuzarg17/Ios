import Foundation

/**
 A request that still needs something from the user: a document, or, without one, the answer to
 [question]. The chat shows [title] for it.
 */
struct AskRequest: Codable, Hashable {
    var title: String
    var text: String
    var question = "Type or paste the text."

    /// The request with what the user typed for it.
    func with(_ answer: String) -> String { "\(text)\n\nWhat I give you for it:\n\(answer)" }
}

/// The ready-made tasks for a document, in the order they are shown; the first six without opening the full list.
enum AskTask: String, CaseIterable, Identifiable {
    case summarise, translate, rewrite, makeShorter, finishWriting, checkGrammar, simplify, checkLogic, findMisleading, solveTasks, answerQuestions, writeReply, readText

    static let first = 6

    var id: String { rawValue }

    /// In English, for the AI: "German".
    static var phoneLanguage: String {
        let code = Locale.preferredLanguages.first.flatMap { Locale(identifier: $0).language.languageCode?.identifier } ?? "en"
        return Locale(identifier: "en").localizedString(forLanguageCode: code) ?? "English"
    }

    var title: String {
        switch self {
        case .summarise: "Summarise"
        case .translate: "Translate"
        case .rewrite: "Rewrite"
        case .makeShorter: "Make shorter"
        case .finishWriting: "Finish writing"
        case .checkGrammar: "Check for grammar"
        case .simplify: "Simplify"
        case .checkLogic: "Check for logic"
        case .findMisleading: "Find misleading info"
        case .solveTasks: "Solve tasks and tests"
        case .answerQuestions: "Answer its questions"
        case .writeReply: "Write a reply"
        case .readText: "Read text"
        }
    }

    func request(language: String = phoneLanguage) -> AskRequest {
        let portion = "Write at most about 1000 characters; if the text needs more, stop at a good place and ask whether to go on."
        let offer = "Use at most about 1000 characters; if there is more, offer to go on. If there is nothing, say so."
        let text = switch self {
        case .summarise: "Summarise this in at most 1000 characters: the main points, the most important first. Answer in \(language)."
        case .translate: "Translate this into \(language). Give only the translation."
        case .rewrite: "Rewrite the text in other words, with the same content and in the same tone, in the language it is written in. \(portion)"
        case .makeShorter: "Shorten the text to about half or less, in the language it is written in. Keep its tone and everything that matters. Give only the shorter text."
        case .finishWriting: "Go on writing where this text ends, in the same language, tone and style. Give only the new part. \(portion)"
        case .checkGrammar: "Find the mistakes in spelling, grammar and punctuation. Give each one a paragraph of its own: the words as they are, the correction, and the reason in a few words. \(offer) Explain in \(language)."
        case .simplify: "Explain the content in simple words and at most 1000 characters, for somebody who doesn't know the subject. Answer in \(language)."
        case .checkLogic: "Look for contradictions, gaps and mistakes in the reasoning, and say for each where it is and what is wrong. \(offer) Answer in \(language)."
        case .findMisleading: "Look for what could mislead the reader or harm them: hidden conditions, unusual terms, claims that can't be right, things that are against common rules. Say for each where it is and why it matters. \(offer) Answer in \(language)."
        case .solveTasks: "Solve the tasks and test questions here. Give the right answer to each, with its number, and the way to it in short. \(offer) Answer in the language of the tasks."
        case .answerQuestions: "Answer the questions asked in this document, one after the other, from what the document itself says. Say so where it doesn't give the answer. Answer in the language of the document."
        case .writeReply: "Write a reply to this letter or message, ready to send, in its language and in a tone that suits it. Leave a clear gap in square brackets for what only I can know."
        case .readText: "Read out all the text."
        }
        return AskRequest(title: title, text: text)
    }
}

/// Things to ask for without a document. [question] is what the AI has to know first; nil if nothing.
enum AskIdea: String, CaseIterable, Identifiable {
    case essay, recipe, cv, post, business, plan, language, story

    var id: String { rawValue }

    var title: String {
        switch self {
        case .essay: "Essay"
        case .recipe: "Recipe"
        case .cv: "CV"
        case .post: "Post"
        case .business: "Business ideas"
        case .plan: "Study plan"
        case .language: "Learn a language"
        case .story: "Bedtime story"
        }
    }

    var question: String? {
        switch self {
        case .essay: "What should the essay be about?"
        case .recipe: "Which dish, or what do you have at home?"
        case .cv: "What have you worked as, where, and for how long?"
        case .post: "What should the post be about?"
        case .business: "How much can you spend, and in which city?"
        case .plan: "What do you want to learn, and by when?"
        case .language: "Which language, and how much do you know already?"
        case .story: nil
        }
    }

    func request(language: String = AskTask.phoneLanguage) -> AskRequest {
        let text = switch self {
        case .essay: "Write a short essay with a clear line of thought."
        case .recipe: "Give me a recipe: what is needed with amounts, then the steps."
        case .cv: "Write a CV from my experience, ready to fill in. Leave gaps in square brackets for what is missing, and invent nothing."
        case .post: "Write a short post for social media."
        case .business: "Give me five business ideas that fit, each with what it costs to begin."
        case .plan: "Make me a study plan by weeks."
        case .language: "Give me a first lesson: ten useful sentences with their meaning and how to say them, and a small exercise."
        case .story: "Tell a short, friendly bedtime story for a child."
        }
        return AskRequest(title: title, text: "\(text) Answer in \(language).", question: question ?? "")
    }
}

/// Short things to ask next. They come from a second small request, and are left out if that goes wrong.
enum AskSuggestions {
    /// For a new document, and after an answer.
    static let forDocument = 5
    static let afterAnswer = 3
    private static let fewest = 3
    private static let longest = 30

    private static let rules = "Each has at most \(longest) characters, is an instruction to you such as \"List the deadlines\", never a question, and is about something that is really there. "

    static let form = JSON.form(["suggestions": .list(of: .aText)])

    /// That of the last question the user [typed], or the phone's: not the document's, which they may not read.
    private static func language(_ typed: String?) -> String {
        guard let typed else { return "Write them in \(AskTask.phoneLanguage)." }
        return "Write them in the language of this sentence of mine: \"\(typed.prefix(200).replacingOccurrences(of: "\n", with: " "))\"."
    }

    static func promptForDocument(done: [String], typed: String?) -> String {
        "Suggest \(forDocument + 2) things I could ask you to do with this document. They suit this kind of document; no plain summary. \(rules)\(language(typed))" + without(done)
    }

    /// Only the last question and answer go along, not the document.
    static func promptAfterAnswer(question: String, answer: String, done: [String], typed: String?) -> String {
        "Suggest \(afterAnswer + 2) things I could ask you to do next. First what the answer itself offers, if it offers something, then something new. \(rules)\(language(typed))"
            + without(done) + "\n\nMy last request:\n\(question.prefix(1000))\n\nYour answer:\n\(answer.suffix(6000))"
    }

    private static func without(_ done: [String]) -> String {
        done.isEmpty ? "" : " Leave out what was already done: " + done.suffix(20).map { String($0.prefix(100)) }.joined(separator: "; ") + "."
    }

    /// The first [count] that can be used; none if there are fewer than three.
    static func usable(_ reply: JSON?, count: Int, done: [String]) -> [String] {
        var seen = Set(done.map { $0.lowercased() })
        let good = (reply?["suggestions"]?.items ?? []).compactMap { $0.text?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && $0.count <= longest && !$0.hasSuffix("?") && seen.insert($0.lowercased()).inserted }
        return good.count >= fewest ? Array(good.prefix(count)) : []
    }
}
