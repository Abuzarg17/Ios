package app.printjet.count

/** What is counted, in the order it is offered; [things] tells the AI what one of them is. */
enum class CountKind(val title: String, internal val things: String) {
    PIPES("Pipes", "pipe or tube. In a stack seen from the end, each pipe's end is one"),
    PILLS("Pills", "pill: tablets and capsules, not their packaging"),
    RODS("Metal rods", "metal rod or bar, such as reinforcing steel. In a bundle seen from the end, each rod's end is one"),
    LUMBER("Lumber", "sawn board, plank or beam. In a stack seen from the end, each board's end is one"),
    LOGS("Logs", "log or tree trunk. In a pile seen from the end, each log's cut face is one"),
    COINS("Coins", "coin, whatever its value"),
    BOXES("Boxes", "box, carton, crate or parcel. In a stack, each box is one"),

    /** Anything: the user frames one of them as the example. */
    OTHER("Other", "")
}
