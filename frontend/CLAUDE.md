# Frontend

React 19 + TypeScript + Vite + TanStack Query/Router + Zustand + Zod + Tailwind + shadcn/ui. Package manager: Yarn.

## Commands & deploy

- Lint is oxlint: `yarn lint` (type-aware, config `.oxlintrc.json`), which also runs the eslint plugins declared under `jsPlugins` in-process. eslint is never invoked as a runner; the `eslint` devDependency exists only to satisfy `eslint-plugin-react-refresh`'s peer requirement, not react-hooks'. `eslint-plugin-react-hooks` declares a peer range that the installed eslint 10 falls outside of — inert, since nothing loads eslint, so do not downgrade eslint to silence it. Errors fail the command, warnings do not — severity in the config decides what blocks. Format: `yarn fmt` (oxfmt). Typecheck: `yarn typecheck` (`tsc -b`).
- Run every check through the `checks` CLI: `.claude/skills/checks/bin/checks fe test [paths]` (it calls `yarn test run`, whose script carries the worker heap through `NODE_OPTIONS`; `vitest.global-setup.ts` pins `TZ=UTC`), `checks fe typecheck`, `checks fe lint`, and `checks changed` before a commit. PR Gate runs the whole suite; a whole local `checks fe test` or `checks fe gate` takes `--full REASON` (ADR 515). A direct `vitest`/`tsc`/`oxlint`/`oxfmt` or the matching yarn script is refused by a hook.
- Deploy is Cloudflare Pages serving plain `vite build` output — no Workers, no wrangler config.

## Type assertions and variables

- No `as` other than `as const` in non-test source (`typescript/consistent-type-assertions`). Narrow with a Zod parse, a type guard or a `switch` ending in `assertNever`; a value type that must not be forged is a class with a private field and static factories (`src/lib/time.ts`). The last `overrides` entry of `.oxlintrc.json` lists the files that held a cast when the rule arrived: remove a file's line when its last cast goes, and never add one.
- No `let` or `var` under `src/shared/sse` (`no-let-in-sse`, ast-grep). State that changes over time is a fold: `scan` and `mailbox` in `src/lib/async.ts` hold the only variables.

## Layer boundaries (oxlint-enforced)

Four layers, each module in exactly one: `pages/` (route slices), `shared/` (co-owned domain modules), `components/` (domain-free React: `ui`/`layout`/`feedback`/`hooks` + vendored `tiptap-*`), `lib/` (domain-free non-React).

- Deep imports matching `@/pages/*/**` are forbidden (`no-restricted-imports` in `.oxlintrc.json`); reach a slice or shared module only through its public API (`@/pages/<slice>`, `@/shared/<concept>`). `src/lib/router.tsx` is the sole exemption.
- Intra-slice imports must be relative (`./components/X`), not `@/pages/...`.
- `components/` and `lib/` are dependency sinks — they must not import page slices.
- A module imported by 2+ slices/domains lives in shared space, never inside a consuming slice.

## Routing

Code-based routes only, defined in `src/lib/router.tsx` with `lazyRoute` (from `src/lib/lazyRoute.tsx`, which never reloads; the `vite:preloadError` listener owns the reload) — no file-based routing, no generated route tree, no `_layout`/`__root` file conventions. Internal navigation uses `<Link>`/`useNavigate`, never `<a href>`.

## React Compiler

`babel-plugin-react-compiler` is enabled in `vite.config.ts`. Do not hand-write `memo`/`useCallback`/`useMemo` for what it covers; manual memoization requires profiling evidence.

`yarn check:compiler-bailouts` fails on any file that bails out of the compiler and is not named in `scripts/compiler-bailouts.allowlist.json`; shrink that list, never grow it. Common causes are `try`/`finally`, value blocks (`??`, `?.`, ternaries) inside `try`/`catch`, writing a ref during render, and `++` on a variable captured by a closure. An `eslint-disable` for a React lint rule also makes the compiler skip the whole component — `reacthooks/rule-suppression` is on to catch that.

## Constants & styling

- Game vocabulary (sinners, affinities, level caps) → `src/shared/gameData/constants.ts`; app config (delays, stale times, colors) → `src/lib/constants/`, split into `app`/`api`/`layout`/`planner`/`theme` and re-exported from its `index.ts`, so every consumer imports `@/lib/constants`. Exception: a module that imports Vite asset queries (`?url`) stays out of the barrel (`@/lib/constants/fonts`), because e2e imports the barrel from Node. A module the app stream's worker reaches imports `@/lib/constants/api` and `@/lib/assertNever` directly: the barrel parses static JSON when it loads and `@/lib/utils` starts i18n, and a worker carries whatever its imports run (`appStreamWorker.imports.test.ts` refuses both). No hardcoded hex colors or magic numbers in components — add to the right module first.
- Color/style exports are `SANITY_INDICATOR_COLORS`, `PASSIVE_INDICATOR_COLORS`, `ACCENT_COLORS`, and `SECTION_STYLES` — there is no `COLORS` export.
- Class merging via `cn` from `src/lib/utils.ts`. `lg:` (1024px) is the mobile/desktop breakpoint.
- Asset paths go through the helpers in `@/shared/assets`, never hardcoded `"/images/..."` strings.

## Forms & debounce

- Forms are hand-rolled controlled components (`useState` + submit handler + mutation). react-hook-form and @hookform/resolvers are NOT installed — do not introduce them.
- No debounce library — debouncing is hand-rolled `setTimeout` + cleanup using `SEARCH_DEBOUNCE_DELAY` from `src/lib/constants.ts`. Don't add a library without a decision. The planner editor does not debounce at all: every store change is written to IndexedDB inside its own task (`pages/planner/lib/writeThrough.ts`).

## Data & i18n

- External data (static JSON, API responses) is validated with Zod at the boundary via `validateData` (`src/lib/validation.ts`); schemas use `.strict()`, types come from `z.infer` — never a parallel interface.
- All user-visible text goes through `t()` (react-i18next).
  `ui-text/no-hardcoded-text` fails on text in JSX and label sites that `lint/ui-text-baseline.json`
  does not name. Lower or remove an entry when you translate it, and never add one.

## Testing

- MSW handlers live in `src/test-utils/handlers.ts`. `vitest.setup.ts` runs the shared server (`src/test-utils/mswServer.ts`) for every file and fails any awaited request no handler matches; a test adds handlers with `server.use(...)`. A test that needs `fetch` itself as the double uses `vi.spyOn(globalThis, 'fetch')`.
- Mock at the boundary the test crosses: HTTP → MSW per-test handlers; pure store state → no mocks; injected adapter → `vi.mock` the adapter module, not fetch.
- Gestures — whether a click reaches the server — belong to `e2e/`, not jsdom: the defects are geometric (an element moving between `mousedown` and `mouseup`, scroll anchoring, a modal intercepting pointer events) and jsdom has no layout to reproduce them. `e2e/src/gestures.ts` carries the primitives and `e2e/README.md` the local invocation.
- A component that unmounts on blur moves everything below it. If a control sits under one, an `e2e` gesture spec has to cover the click — `docs/testing-principles.md` §13 governs what it may assert.
