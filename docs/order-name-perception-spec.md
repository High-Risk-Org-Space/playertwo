# Order-name perception spec

What it does: a player types a quantified order using the name they see in game
("get 20 eye of ender") or the registry id ("get 20 minecraft:ender_eye"), and
the companion perceives exactly that item/block — every registered one, not a
sample.

## Every situation

1. **Display name, unique.** "get 1 <display name>" resolves to exactly the
   id whose localized display name that is. Case, apostrophes and punctuation
   as typed by a player do not change the result.
2. **Registry id.** "get 1 <namespace:path>" resolves to exactly that id,
   for every registered item and every registered block, including blocks
   with no item form.
3. **Ambiguous display name.** Several ids share one display text (music
   discs, potions). The display form must not silently pick one: it declines,
   and the id form is the way to name exactly one. Ambiguous names are listed
   explicitly with every id sharing them, never hidden.
4. **No localized display name.** A registry entry whose language key has no
   translation has no name a player would type. It is listed as such; its id
   form must still resolve. It is never counted as display-name success.
5. **Word order / plurals.** Display names whose word order differs from the
   id path ("eye of ender" / `ender_eye`) resolve by the display name itself,
   not per-item aliases. No per-item alias table; if one ever proves
   unavoidable it is listed here with the evidence.
6. **Modded content.** Whatever is in the item/block registries when the
   server loads is perceived the same way; no namespace is special-cased
   (vanilla preference only breaks ties the spec already declares ambiguous
   or identical-path, and identical display text is ambiguous per rule 3).
7. **Chained orders.** Each part of "get 20 X then get 28 Y" is perceived
   independently; one unperceived part fails the whole order loudly (empty),
   never silently drops that part.

## Evidence

Exhaustive, no sampling: the in-game `companion perception` check iterates
every entry of the item and block registries, runs both order forms through
the same parser chat uses, and reports denominator plus full lists of
unresolved, wrong-id, ambiguous and no-display-name entries. Pass means:
zero unresolved, zero wrong-id; ambiguous and no-name entries listed and
handled per rules 3–4. The falsifier is this check's first run.
