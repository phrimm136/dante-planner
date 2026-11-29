import fs from 'node:fs'
import path from 'node:path'
import { describe, expect, it } from 'vitest'

const SRC = path.resolve(path.dirname(new URL(import.meta.url).pathname), '../../../..')
const ENTRY = path.join(SRC, 'shared/sse/worker/appStreamWorker.ts')
const STATIC_ROOT = path.resolve(SRC, '../../static')
const SOURCE_SUFFIXES = ['', '.ts', '.tsx', '/index.ts', '/index.tsx']

const DENIED_PACKAGES = ['react', 'react-dom', '@tanstack/react-query', 'i18next', 'react-i18next']
const DENIED_MODULES = [
  '@/lib/i18n',
  '@/lib/utils',
  '@/lib/api',
  '@/lib/constants',
  '@/lib/constants/planner',
]

const STATIC_IMPORT = /^\s*(?:import|export)\s+(?!type\b)(?:[^'";]*?\s+from\s+)?['"]([^'"]+)['"]/gm
const DYNAMIC_IMPORT = /\bimport\(\s*['"]([^'"]+)['"]\s*\)/g
const COMMENTS = /\/\*[\s\S]*?\*\/|\/\/[^\n]*/g
const PAGE_GLOBAL = /\b(window|document|localStorage)\b/g

type Reached =
  | { readonly kind: 'source'; readonly file: string }
  | { readonly kind: 'static'; readonly file: string }
  | { readonly kind: 'package'; readonly name: string }

function resolveSource(base: string): string {
  const file = SOURCE_SUFFIXES.map((suffix) => base + suffix).find(
    (candidate) => fs.existsSync(candidate) && fs.statSync(candidate).isFile(),
  )
  if (file === undefined) throw new Error(`cannot resolve ${base}`)
  return file
}

function resolve(specifier: string, from: string): Reached {
  if (specifier.startsWith('@/'))
    return { kind: 'source', file: resolveSource(path.join(SRC, specifier.slice(2))) }
  if (specifier.startsWith('.'))
    return { kind: 'source', file: resolveSource(path.resolve(path.dirname(from), specifier)) }
  if (specifier.startsWith('@static/'))
    return { kind: 'static', file: path.join(STATIC_ROOT, specifier.slice('@static/'.length)) }
  return { kind: 'package', name: specifier }
}

function codeOf(file: string): string {
  return fs.readFileSync(file, 'utf-8').replace(COMMENTS, '')
}

function importsOf(file: string): readonly string[] {
  const code = codeOf(file)
  return [...code.matchAll(STATIC_IMPORT), ...code.matchAll(DYNAMIC_IMPORT)].map(
    (match) => match[1]!,
  )
}

interface Graph {
  readonly files: Set<string>
  readonly statics: Set<string>
  readonly packages: Set<string>
}

function reachedFrom(entry: string): Graph {
  const graph: Graph = { files: new Set(), statics: new Set(), packages: new Set() }
  const visit = (file: string): void => {
    if (graph.files.has(file)) return
    graph.files.add(file)
    importsOf(file).forEach((specifier) => {
      const reached = resolve(specifier, file)
      if (reached.kind === 'package') graph.packages.add(reached.name)
      else if (reached.kind === 'static') graph.statics.add(reached.file)
      else visit(reached.file)
    })
  }
  visit(entry)
  return graph
}

function pageGlobalsIn(file: string): readonly string[] {
  return [...codeOf(file).matchAll(PAGE_GLOBAL)].map(
    (match) => `${path.relative(SRC, file)}: ${match[1]!}`,
  )
}

function deniedPackage(name: string): boolean {
  return DENIED_PACKAGES.some((denied) => name === denied || name.startsWith(`${denied}/`))
}

describe('the app stream worker import graph', () => {
  it('reaches no React, query client, i18n, utils or api module', () => {
    const { files, statics, packages } = reachedFrom(ENTRY)
    const deniedFiles = DENIED_MODULES.map((specifier) => resolve(specifier, ENTRY)).flatMap(
      (reached) => (reached.kind === 'source' && files.has(reached.file) ? [reached.file] : []),
    )

    expect(files.has(ENTRY)).toBe(true)
    expect(deniedFiles.map((file) => path.relative(SRC, file))).toEqual([])
    expect([...packages].filter(deniedPackage)).toEqual([])
    expect([...statics].map((file) => path.relative(STATIC_ROOT, file))).toEqual([])
  })

  it('reaches no module whose code names a page global', () => {
    const { files } = reachedFrom(ENTRY)

    expect([...files].flatMap(pageGlobalsIn)).toEqual([])
  })
})
