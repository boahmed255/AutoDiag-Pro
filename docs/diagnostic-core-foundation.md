# Diagnostic Core Foundation

This branch introduces a transport-independent diagnostic foundation for AutoDiag Pro.

## Boundaries
- `TransportState`: phone-to-adapter connection only.
- `EcuState`: adapter-to-vehicle ECU/protocol response only.
- `SessionPhase`: application workflow only.
- `ObdCommandQueue`: serializes commands; concrete Bluetooth/Wi-Fi/USB transports implement `ObdCommandChannel`.
- `ObdDecoders`: Mode 01 scaling and SAE two-byte DTC decoding.
- `UdsDecoder`: positive and negative UDS response parsing after ISO-TP reassembly.

## Safety and limitations
- This is a foundation, not a complete vehicle diagnostic stack.
- UDS parser expects a reassembled ISO-TP payload; CAN framing, Flow Control and multi-frame reassembly are separate work.
- Mode 04, UDS writes (0x2E), routines and actuator tests must be guarded by vehicle-specific support, stable voltage, explicit confirmation and a no-auto-retry policy.
- A successful adapter connection never implies ECU readiness.
- Automatic reconnection budget defaults to three retries with 1s, 2s and 4s delays.

## Next implementation increments
1. Add concrete ELM327 command-channel adapter around the existing Bluetooth Classic and Wi-Fi sockets.
2. Route existing live polling and scan commands through the serialized queue.
3. Add unit tests for DTC/PID/UDS parsing and state transitions.
4. Add ISO-TP transport and simulator integration.
