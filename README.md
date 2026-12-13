# Raidlog

Logs the raids you finish (Chambers of Xeric, Theatre of Blood, Tombs of Amascut and The Fractured Archive) to a [Raidlog](https://raids.cetmoe.dev) server: duration, team size, mode or raid level, deaths and points.

## Setup

1. On the Raidlog site, open **Plugin** and create a token.
2. In RuneLite, open the Raidlog plugin settings, paste the token, check the server URL and turn on **Upload raids**.
3. Log in: the chatbox says which account the plugin logs raids for.

## Where the data comes from

| | Duration | Team size | Mode / level | Points |
|---|---|---|---|---|
| CoX | End-of-raid message | Party size varbit | Kill count message | Game (team and personal) |
| ToB | Total completion time | Party orbs and names | Wave / kill count messages | No points (MVPs not tracked) |
| ToA | Total completion time | Party orbs and names | Raid level varbit | From the [Tombs of Amascut](https://runelite.net/plugin-hub/show/tombs-of-amascut) plugin's points tracker, if installed |
| TFA | Total completion time | Party orbs and names | (none) | From [The Fractured Archive](https://runelite.net/plugin-hub/show/the-fractured-archive) plugin's points tracker, if installed and allowed to share points with other plugins |

Party names are only used for team size and kept in the saved file; uploads never include other players' names. Party members' uploads of the same raid share a `raid_key` instead (see below).

## Saved raids

Every raid you finish is saved on your computer, whether or not uploading is on, in `.runelite/plugin-data/raidlog/` in your home folder:

- `raids.jsonl`: every raid, one JSON object per line, newest last.
- `outbox/`: raids waiting to be uploaded. If the server can't be reached when a raid ends (no internet, server down, wrong token), the raid stays here and is sent again every 5 minutes and whenever the plugin starts or its server settings change. A raid leaves the outbox once the server takes it, or if the server rejects it as invalid (it stays in `raids.jsonl`).

## Raid format

Each line of `raids.jsonl`, and each upload, is a raid in the same JSON format, described by [docs/raid.schema.json](docs/raid.schema.json), so other sites and tools can read it too:

```json
{
  "format": "raidlog-raid",
  "version": 1,
  "id": "0b6c2a4e-6f0e-4d8a-9a51-3d4c3f6a9b21",
  "raid_key": "toa:302:2:1800:2026-11-29T18:30",
  "player": "Some Player",
  "raid": "toa",
  "raid_level": 300,
  "completed_at": "2026-11-29T18:30:00Z",
  "duration_seconds": 1800,
  "team_size": 2,
  "party": ["Some Player", "Friend"],
  "deaths": 0,
  "points": 21000,
  "team_points": 40000,
  "chest_item_ids": [27277, 27283]
}
```

A field that isn't known is left out. Uploads always leave out `party`; only the saved file has it. `id` stays the same across upload retries, so a server should use it to avoid logging a raid twice. `raid_key` is the same in every party member's upload of one raid (raid, world, team size, the game's completion time in whole seconds, and `completed_at` rounded to the nearest minute in UTC), so a server can merge those uploads into one raid. Players whose clocks differ can round to different minutes, so a server may also want to match keys one minute apart.

Uploads are sent as `POST <server URL>/api/plugin/raids` with the header `Authorization: Bearer <API token>`. Any server that accepts this request can receive raids from the plugin.
