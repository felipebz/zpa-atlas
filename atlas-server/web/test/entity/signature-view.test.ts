import {describe, expect, it} from "vitest";
import {overloadSignatures} from "../../src/entity/signature-view";

describe("overloadSignatures", () => {
  it("marks the parameters that tell an overload from the others, by place, name and type", () => {
    const [first, second] = overloadSignatures([
      "HR.PKG.LOG_EVENT(P_TEXT IN VARCHAR2, P_LEVEL IN NUMBER)",
      "HR.PKG.LOG_EVENT(P_TEXT IN VARCHAR2, P_LEVEL IN VARCHAR2, P_CODE IN NUMBER)"
    ], "LOG_EVENT");
    expect(first).toEqual([{ text: "P_TEXT VARCHAR2", differs: false }, { text: "P_LEVEL NUMBER", differs: true }]);
    expect(second.map(p => p.differs)).toEqual([false, true, true]);
  });

  it("gives a routine without a parameter list no parameters", () => {
    expect(overloadSignatures(["HR.PKG.RESET", "HR.PKG.RESET(P_ALL IN BOOLEAN)"], "RESET")[0]).toEqual([]);
  });
});
