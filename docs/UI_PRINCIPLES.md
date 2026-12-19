# UI quality contract

Owner direction: Jeel Unbound. Android first, separate native iOS later. Research reviewed 20 November 2026 by the UI psychology and philosophy review tasks.

The job is to help someone find, review and share their friends' photos with less effort. Finishing the task is success. Time spent in the app is not a success metric. Exceptional quality is a goal to demonstrate through evaluation, not a claim of universal superiority.

## Decisions

1. Put the friend and the photos first. Use a familiar friends list and detail screen, readable system type, restrained color and generous spacing. No chat composer, feed, streaks or urgency badges.
2. Keep the next action clear. Friend detail will show identity, selected count, date-grouped adaptive photo grid, then an inset-safe Send button. Show checkmarks and selection state, full-screen preview and Deselect all. Uncertain face matches belong in a separate review state, initially unselected.
3. Respect control. Explain enrollment and recipient-encrypted face-reference exchange before initial consent. Gallery scope and optional contacts are separate choices. Later scans silently recheck permission; they do not repeat consent prompts. A denied or limited permission gets an inline state and a user-triggered recovery action.
4. Use truthful feedback. Local Send records an intent, not delivery. Failed handoff restores pending photos. Undo remains reachable in history and cannot recall an external copy. No delivery ticks or fabricated progress percentages.
5. Make comfort observable. Minimum 48dp interactive targets; 16sp starting body text; text contrast at least 4.5:1 and meaningful non-text controls 3:1. Use light and dark themes. Do not depend on color or gestures alone. Respect motion settings and preserve selection through rotation and restart.
6. Preserve honesty at each checkpoint. The UI must distinguish live account availability, private local setup, offline pairing and actual gallery suggestions. A test vector is not a face match, a template is not anonymous data, and an encrypted relay is not a fully decentralized service.

## Evaluation before public release

| Check | Acceptance criterion |
| --- | --- |
| Screen sizes | Review small phone, landscape and large display screenshots; no clipping or hidden actions |
| Large text | 200% font scale, including dialogs, counts and Send |
| Assistive access | TalkBack can select, preview, share and undo with meaningful names and states |
| Permissions | Denied, selected-only, full and revoked access remain understandable and recoverable |
| Photo correctness | A consenting tester can remove a wrong match before sharing; uncertainty is visible |
| Understanding | Testers correctly explain who selects the recipient and what Undo can restore |
| Task benefit | Compare review-to-sharesheet time with manual sharing; track wrong selections alongside time |

These are release criteria, not results. The friend-inbox screenshots show the actual native review grid with fictional test photos. User evaluation with consenting people is pending.

## Research and limits

- [Apple design principles](https://developer.apple.com/design/human-interface-guidelines/design-principles) and [privacy](https://developer.apple.com/design/human-interface-guidelines/privacy) inform purpose, agency and responsibility. Android keeps its own platform conventions.
- [Apple motion guidance](https://developer.apple.com/design/human-interface-guidelines/motion) supports purposeful, restrained motion. It does not prove a particular animation makes an app comfortable.
- [Android accessibility](https://developer.android.com/design/ui/mobile/guides/foundations/accessibility), [canonical layouts](https://developer.android.com/develop/adaptive-apps/guides/canonical-layouts), [permissions](https://developer.android.com/training/permissions/requesting) and [selected photo access](https://developer.android.com/about/versions/14/changes/partial-photo-video-access) provide platform constraints.
- [Android sharing](https://developer.android.com/develop/ui/compose/sharing/send) supports the native handoff. Choosing a destination is not proof of recipient delivery.
- [Ryan and Deci, 2000](https://www.selfdeterminationtheory.org/SDT/documents/2000_RyanDeci_SDT.pdf) provides a theory of autonomy, competence and relatedness. Applying it to this app is a design inference, not a clinical or addiction claim.
- [Tuch et al., 2012](https://www.sciencedirect.com/science/article/abs/pii/S1071581912001127) studied visual complexity and first impressions of website screenshots. That does not directly establish Android task usability.
- [Shen et al., USENIX 2021](https://www.usenix.org/conference/usenixsecurity21/presentation/shen-bingyu) studied permission-scope understanding. Plain-language purpose and scope need testing in this app as well.

Security review baseline: [OWASP MASVS-STORAGE-1](https://mas.owasp.org/MASVS/controls/MASVS-STORAGE-1/). Visual polish does not replace safe storage or authorization.
