namespace ReVenera;

internal enum ReaderMode { Single, Spread, Scroll }
internal enum ReaderDirection { LeftToRight, RightToLeft, TopToBottom }

// Logical offsets increase in reading order, independently of the physical
// direction of the scroll bar. The transform is its own inverse.
internal readonly record struct PageAxis(ReaderMode Mode, ReaderDirection Direction)
{
    internal bool Continuous => Mode == ReaderMode.Scroll;
    internal bool Vertical => Direction == ReaderDirection.TopToBottom;
    internal bool Reverse => Direction == ReaderDirection.RightToLeft;
    internal int Step(int x, int y) => Vertical ? y : Reverse ? -x : x;
    internal double LogicalOffset(double physical, double range) => Reverse ? range - physical : physical;
}

internal sealed record PageTurns(uint Count, int? Previous, int? Next, int Automatic);
internal sealed record ChapterTurns(int? Previous, int? Next);

internal sealed record Reading(uint Total, ComicIndex? Comic)
{
    internal int[] Starts { get; } = Comic?.Chapters.ToArray() ?? [];
    internal ComicPage? Entry(uint page) => Comic?.Pages[page];

    internal PageTurns Turns(uint page, ReaderMode mode, bool canPrevious = false, bool canNext = false) =>
        SharedRules.Call<PageTurns>(new { op = "turns", page, Total, Starts, columns = mode == ReaderMode.Spread ? 2 : 1,
            canPrevious, canNext });

    internal static ChapterTurns Adjacent(OnlineChapter[] chapters, int index) =>
        SharedRules.Call<ChapterTurns>(new { op = "adjacent", index, groups = chapters.Select(ch => ch.Group) });

    internal static uint Clamp(uint page, uint total) =>
        SharedRules.Call<uint>(new { op = "page", page = Math.Min(page, int.MaxValue), total });

    internal static uint Number(uint page) =>
        SharedRules.Call<uint>(new { op = "number", page, fromOne = false, toOne = true });

    internal static uint Index(uint page) =>
        SharedRules.Call<uint>(new { op = "number", page, fromOne = true, toOne = false });

    internal static string BookmarkKey(string book, string key, uint page) =>
        SharedRules.Call<string>(new { op = "bookmarkKey", book, key, page });
}
