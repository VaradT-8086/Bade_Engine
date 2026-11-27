package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.RegisterValue;
import edu.mitwpu.bade.arch.ResolvedAddress;
import edu.mitwpu.bade.debug.StopReason;

import java.util.List;
import java.util.Optional;

/** Everything fetched after one stop, applied to {@link AppState} in a single UI update. */
record StopSnapshot(StopReason reason, Optional<String> signal, long staticPc, boolean pcInsideBinary,
                    Optional<Long> loadBase, List<RegisterValue> registers, List<FrameRow> frames,
                    boolean stackTruncated, Optional<String> mapping, ResolvedAddress resolved,
                    Optional<CrashReport> crash) {}
