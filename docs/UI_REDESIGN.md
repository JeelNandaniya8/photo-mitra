# Photo-first native interface

21 November 2026. Replaces the setup-heavy interface rejected by the founder.

Psychology, philosophy and UI art-direction reviews inspected the actual earlier screens. The shared finding was a task hierarchy problem: setup, unavailable actions and oversized empty cards displaced the photos.

The new default destination is Photos, with fixed Photos/People navigation. Permissions are contextual; People makes the unavailable friend service explicit. Privacy and build details are secondary. The warm neutral/deep green system is shared by the gallery and full-screen viewer. Real device photos are grouped by date. A persistent Sample preview label separates five bundled licensed photographs from the device library and matching results.

The five photographs and their sources are recorded in [Sample photography](SAMPLE_PHOTOGRAPHY.md). No network permission was added. The viewer is not exported and accepts only numeric MediaStore image URIs or an enumerated bundled sample. Decode size and photo-query count remain bounded. The existing encrypted sharing core is unchanged.

Verification: 21 core tests and 9 emulator tests passed, including permission cancellation, Photos/People navigation, explicit sample labelling, five decoded sample bitmaps, actual MediaStore thumbnails and full-screen preview. Strict lint passed. Minimum calculated text contrast is 5.83:1 in light mode and 6.96:1 in dark mode. Device screenshots cover light/dark, 200% text at 320dp, landscape, permission-empty, People and the full-screen viewer. These checks do not establish universal visual quality or replace human usability feedback.

Current implementation still lacks account verification, friend connections and real face recognition. This redesign does not claim those capabilities.

Skills: ui-design-system; bounded reviews used secure-code-review and test-strategy. Psychology/philosophy reviews reused the existing ethics, trust and UX research.
