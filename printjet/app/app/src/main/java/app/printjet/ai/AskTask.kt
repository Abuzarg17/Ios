package app.printjet.ai

import app.printjet.ui.Shortcut
import java.util.Locale

/**
 * A request that still needs something from the user: a document, or, without one, the answer
 * to [question]. The chat shows [title] for it.
 */
data class Request(val title: String, val text: String, val question: String = "Type or paste the text.") {
    /** The request with what the user typed for it. */
    fun with(answer: String) = "$text\n\nWhat I give you for it:\n$answer"
}

internal val phoneLanguage: String get() = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)

/** The ready-made tasks for a document, in the order they are shown; the first [FIRST] without opening the full list. */
enum class AskTask(val title: String, val shortcut: Shortcut? = null, private val text: (language: String) -> String) {
    SUMMARISE("Summarise", Shortcut.SUMMARISE, { "Summarise this in at most 1000 characters: the main points, the most important first. Answer in $it." }),
    TRANSLATE("Translate", null, { "Translate this into $it. Give only the translation." }),
    REWRITE("Rewrite", Shortcut.REWRITE, { "Rewrite the text in other words, with the same content and in the same tone, in the language it is written in. $PORTION" }),
    MAKE_SHORTER("Make shorter", Shortcut.MAKE_SHORTER, { "Shorten the text to about half or less, in the language it is written in. Keep its tone and everything that matters. Give only the shorter text." }),
    FINISH_WRITING("Finish writing", Shortcut.FINISH_WRITING, { "Go on writing where this text ends, in the same language, tone and style. Give only the new part. $PORTION" }),
    CHECK_GRAMMAR(
        "Check for grammar", Shortcut.CHECK_GRAMMAR,
        { "Find the mistakes in spelling, grammar and punctuation. Give each one a paragraph of its own: the words as they are, the correction, and the reason in a few words. $OFFER Explain in $it." }
    ),
    SIMPLIFY("Simplify", Shortcut.SIMPLIFY, { "Explain the content in simple words and at most 1000 characters, for somebody who doesn't know the subject. Answer in $it." }),
    CHECK_LOGIC(
        "Check for logic", Shortcut.CHECK_LOGIC,
        { "Look for contradictions, gaps and mistakes in the reasoning, and say for each where it is and what is wrong. $OFFER Answer in $it." }
    ),
    FIND_MISLEADING(
        "Find misleading info", Shortcut.FIND_MISLEADING,
        { "Look for what could mislead the reader or harm them: hidden conditions, unusual terms, claims that can't be right, things that are against common rules. Say for each where it is and why it matters. $OFFER Answer in $it." }
    ),
    SOLVE_TASKS(
        "Solve tasks and tests", Shortcut.SOLVE_TASKS,
        { "Solve the tasks and test questions here. Give the right answer to each, with its number, and the way to it in short. $OFFER Answer in the language of the tasks." }
    ),
    ANSWER_QUESTIONS("Answer its questions", null, { "Answer the questions asked in this document, one after the other, from what the document itself says. Say so where it doesn't give the answer. Answer in the language of the document." }),
    WRITE_REPLY("Write a reply", null, { "Write a reply to this letter or message, ready to send, in its language and in a tone that suits it. Leave a clear gap in square brackets for what only I can know." }),
    READ_TEXT("Read text", null, { "Read out all the text." });

    fun request(language: String = phoneLanguage) = Request(title, text(language))

    companion object {
        const val FIRST = 6

        fun of(shortcut: Shortcut?): AskTask? = shortcut?.let { s -> entries.firstOrNull { it.shortcut == s } }
    }
}

private const val PORTION = "Write at most about 1000 characters; if the text needs more, stop at a good place and ask whether to go on."
private const val OFFER = "Use at most about 1000 characters; if there is more, offer to go on. If there is nothing, say so."

/** Things to ask for without a document. [question] is what the AI has to know first; null if nothing. */
enum class Idea(val title: String, val question: String?, private val text: String) {
    ESSAY("Essay", "What should the essay be about?", "Write a short essay with a clear line of thought."),
    RECIPE("Recipe", "Which dish, or what do you have at home?", "Give me a recipe: what is needed with amounts, then the steps."),
    CV("CV", "What have you worked as, where, and for how long?", "Write a CV from my experience, ready to fill in. Leave gaps in square brackets for what is missing, and invent nothing."),
    POST("Post", "What should the post be about?", "Write a short post for social media."),
    BUSINESS("Business ideas", "How much can you spend, and in which city?", "Give me five business ideas that fit, each with what it costs to begin."),
    PLAN("Study plan", "What do you want to learn, and by when?", "Make me a study plan by weeks."),
    LANGUAGE("Learn a language", "Which language, and how much do you know already?", "Give me a first lesson: ten useful sentences with their meaning and how to say them, and a small exercise."),
    STORY("Bedtime story", null, "Tell a short, friendly bedtime story for a child.");

    fun request() = Request(title, "$text Answer in $phoneLanguage.", question.orEmpty())
}
