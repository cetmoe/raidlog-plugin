# Raidlog

Logs the raids you finish (Chambers of Xeric, Theatre of Blood, Tombs of Amascut and The Fractured Archive) to a [Raidlog](https://dev.cetmoe.dev) server: duration, team size, mode or raid level, deaths and points.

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

Each party member running the plugin uploads the same raid; the server merges them into one raid with everyone in it.
