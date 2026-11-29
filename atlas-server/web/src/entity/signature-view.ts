import {displayParts} from "../shared/names";

// The parameter lists of a routine's overloads, without the page: each parameter with its type, those that tell an
// overload from the others marked.

/** A parameter as an overload shows it (`P_LOT VARCHAR2`), [differs] when not every overload has it at that place. */
export interface SignaturePart {
  text: string;
  differs: boolean;
}

/**
 * The parameters of each overload, by its [display] and the routine's [name]: a parameter differs when another
 * overload has no parameter of the same name and type at the same place. A routine without a list has none.
 */
export function overloadSignatures(displays: string[], name: string): SignaturePart[][] {
  const lists = displays.map(display => (displayParts(display, name).params ?? []).map(p => p.type ? `${p.name} ${p.type}` : p.name));
  return lists.map(list => list.map((text, at) => ({ text, differs: lists.some(other => other[at] !== text) })));
}
