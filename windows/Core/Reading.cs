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

internal sealed record Reading(uint Total, ComicIndex? Comic)
{
    internal ComicPage? Entry(uint page) => Comic?.Pages[page];

    private bool SameChapter(uint a, uint b) => Comic == null ||
        (Comic.Pages[a].Group, Comic.Pages[a].Chapter) == (Comic.Pages[b].Group, Comic.Pages[b].Chapter);

    internal uint Span(uint start, ReaderMode mode) =>
        mode == ReaderMode.Spread && start + 1 < Total && SameChapter(start, start + 1) ? 2u : 1u;

    internal uint Previous(uint start, ReaderMode mode)
    {
        if (start == 0) return 0;
        if (mode != ReaderMode.Spread || start == 1 || !SameChapter(start - 2, start - 1)) return start - 1;
        // Preserve odd final pages when stepping back across a chapter boundary.
        if (Comic != null && !SameChapter(start - 1, start) &&
            (start - Comic.Chapters.Last(n => n < start)) % 2 != 0) return start - 1;
        return start - 2;
    }
}
