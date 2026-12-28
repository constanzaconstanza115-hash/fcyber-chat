# Audit round 12 (2026-12-28): voice and video calls

Read: `CallManager.kt`, `GroupCallManager.kt`, the call routing in `ChatSession.handleDelivery`
and `ChatForegroundService.kt`.

## Checked, fine

- Who can ring: only contacts (1:1), and only verified members of a group we hold (group calls).
  Blocked senders are dropped before any of this. An offer that waited a minute or more in the
  relay does not ring.
- Microphone and camera: nothing is opened when a call rings. Audio (and video for a video call)
  starts only after Accept, or when we start the call ourselves.
- IP address: every peer connection uses `IceTransportsType.RELAY` through our own TURN, so
  neither side learns the other's IP.
- Media encryption: a per-call key from shares exchanged inside the end-to-end channel
  (FrameCryptor). An offer without the share (older app) is refused.
- Call ids: 16 random bytes from SecureRandom, sent only inside the end-to-end channel.

## Fixed (defence in depth, not published)

1. 1:1 calls: answer, ICE and hangup were matched on the call id only. They are now also required
   to come from the person the call is with (`CallManager.isCurrentPeer`, checked in
   `ChatForegroundService`).
2. Group calls: a signal was matched on the call id only, while the sender had been checked to be
   a member of the group named in the signal. A member of another group we share, who knew the
   call id (for example someone removed from this group during the call), could join this group's
   call. Now the call id and the group must both match (`GroupCallManager.onSignal`).

Neither was reachable without already knowing a random call id. The app builds; the unit tests
pass. A real check needs 2 phones (1:1) and 3 phones (group).

## Still open (owner decision from before)

Whether the incoming-call screen on a locked phone shows the contact's name.
