package sdlc.check;
record Approval(MandateVerdict.State state, Basis basis, String reason) {
    enum Basis { REVIEW, BASE_TIP, NONE }
}
