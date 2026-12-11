package com.madgrades.coursedb

/**
 * A version of one key's fact for one period, from the edition that recorded it until the one that
 * superseded it. [value] decides whether two editions print the same fact. [printedIn] is the
 * newest edition still printing it and [location] where that edition printed it (such as its page),
 * so a citation points at the newest printing; neither makes a new version.
 */
class Version<K, V, L>(
  val key: K,
  val periodId: String,
  val value: V,
  var location: L,
  val edition: Edition,
  var supersededSeq: Int? = null,
) {
  var printedIn: Edition = edition

  val recordedSeq: Int
    get() = edition.seq
}

/** One edition's facts: each key's value and where the edition printed it. */
class EditionFacts<K, V, L>(val edition: Edition, val facts: Map<K, Pair<V, L>>)

/**
 * The versions of a latest-policy source's facts (docs/DATA-HISTORY.md in madgrades.com). Walks
 * each period's editions in order, opening a version when a key's fact first appears or changes,
 * and closing the one before with the edition's seq. As the source is a latest one, the open
 * versions of every period but the newest are closed by the first later period's edition after
 * them, so the open versions left are the current ones.
 */
fun <K, V, L> latestVersions(editions: List<EditionFacts<K, V, L>>): List<Version<K, V, L>> {
  val all = mutableListOf<Version<K, V, L>>()
  val byKey = editions.groupBy { it.edition.key }.toSortedMap()
  val keyOrder = byKey.keys.toList()
  for ((k, key) in keyOrder.withIndex()) {
    val open = HashMap<K, Version<K, V, L>>()
    for (edition in byKey.getValue(key)) {
      val seq = edition.edition.seq
      for ((id, version) in open.entries.toList()) {
        if (edition.facts[id]?.first != version.value) {
          version.supersededSeq = seq
          open.remove(id)
        }
      }
      for ((id, fact) in edition.facts) {
        open[id]?.let {
          it.printedIn = edition.edition
          it.location = fact.second
          continue
        }
        Version(id, key, fact.first, fact.second, edition.edition).also {
          open[id] = it
          all.add(it)
        }
      }
    }
    if (k < keyOrder.size - 1) {
      val later = keyOrder.drop(k + 1).flatMap { byKey.getValue(it) }.map { it.edition.seq }
      for (version in open.values) {
        version.supersededSeq =
          later.filter { it > version.recordedSeq }.minOrNull()
            ?: error("$key: no later edition supersedes seq ${version.recordedSeq}")
      }
    }
  }
  return all
}
