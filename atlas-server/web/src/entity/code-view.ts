import type {CodeAt, EntityDetail, FileObject, Location} from "../shared/api";
import type {Half} from "./entity-view";
import {halfOf} from "./entity-view";

// The code an entity's page shows, without the page: the spec and body it is written in, the object of the file around
// it, and the lines an address marks.

/**
 * Where one half of an entity is written: its file and its lines, from its first to its last; inside a Forms module,
 * the piece of code ([unit]) they are in, numbered as its code page numbers them.
 */
export interface CodeHalf {
  half: Half | null;
  path: string;
  from: number;
  to: number;
  unit: CodeAt | null;
}

const HALF_ORDER = (half: Half | null) => half === "spec" ? 0 : half === "body" ? 1 : 2;

/** [location]'s lines: in the file, or in the Forms code it is in, which keeps the module text's lines one for one. */
function halfAt(half: Half | null, d: Location): CodeHalf {
  if (d.code === null) return { half, path: d.path, from: d.span.startLine, to: d.span.endLine, unit: null };
  return { half, path: d.path, from: d.code.line, to: d.code.line + d.span.endLine - d.span.startLine, unit: d.code };
}

/**
 * The halves of [entity] written in code the page can show: its own definitions and its partner's (a routine's body
 * seen from its spec), one per half, the spec first; a Forms package's halves are its specification and its body.
 */
export function codeHalves(entity: Pick<EntityDetail, "definitions" | "partners">): CodeHalf[] {
  const own = entity.definitions.map(d => ({ half: halfOf(d.code ?? d), d }));
  const others = entity.partners.flatMap(p => p.definitions
    .map(d => ({ half: halfOf(d.code ?? d) ?? (p.direction === "IN" ? "body" as const : "spec" as const), d })));
  const halves: CodeHalf[] = [];
  for (const { half, d } of [...own, ...others]) {
    if (!halves.some(h => h.half === half)) halves.push(halfAt(half, d));
  }
  return halves.sort((a, b) => HALF_ORDER(a.half) - HALF_ORDER(b.half));
}

/** The half shown: the one [asked] when there is one, else a package's or type's spec, else the body, else the first. */
export function chosenHalf(halves: CodeHalf[], kind: string, asked: string | null): CodeHalf | null {
  const find = (half: string) => halves.find(h => h.half === half);
  return (asked ? find(asked) : undefined) ?? (["PACKAGE", "TYPE"].includes(kind) ? find("spec") : undefined) ?? find("body") ?? halves[0] ?? null;
}

/** The file's object around [range] and what of it the range leaves out. */
export interface CodeContext {
  /** The object the range is in (null outside any), [self] when the range is that object's own. */
  object: FileObject | null;
  self: boolean;
  /** The object's last line: the line before the next object, or the file's last. */
  end: number;
  /** The first line the excerpt may grow up to (the line after the object's first, which the page always shows). */
  start: number;
  /** The object's members above and below the range. */
  above: number;
  below: number;
}

/** The context of [range] among the [objects] of a file of [lineCount] lines. */
export function codeContext(objects: FileObject[], lineCount: number, range: { from: number; to: number }): CodeContext {
  let object: FileObject | null = null;
  for (const candidate of objects) if (candidate.line <= range.from && (object === null || candidate.line > object.line)) object = candidate;
  const next = objects.filter(o => o.line > range.from).reduce((n, o) => Math.min(n, o.line), lineCount + 1);
  const end = Math.max(range.to, next - 1);
  if (object === null) return { object, self: false, end, start: 1, above: 0, below: 0 };
  const self = object.line === range.from;
  return {
    object, self, end, start: object.line + 1,
    above: object.members.filter(m => m.line > object.line && m.line < range.from).length,
    below: object.members.filter(m => m.line > range.to && m.line <= end).length
  };
}

/** The lines an address marks (`#L388-L452`), or null. */
export function markedLines(hash: string): { from: number; to: number } | null {
  const match = /^#L(\d+)-L(\d+)$/.exec(hash);
  return match ? { from: Number(match[1]), to: Number(match[2]) } : null;
}
