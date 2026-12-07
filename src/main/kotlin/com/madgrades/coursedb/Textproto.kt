package com.madgrades.coursedb

import com.google.protobuf.Message
import com.google.protobuf.TextFormat
import java.nio.file.Files
import java.nio.file.Path

/** Reads the textproto file at [path] into [builder], returning it. */
internal fun <B : Message.Builder> readTextproto(path: Path, builder: B): B {
  TextFormat.getParser().merge(Files.readString(path), builder)
  return builder
}
