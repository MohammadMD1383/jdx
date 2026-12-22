package dev.jdx.scalafix

/** Shapes only Scala 3 writes: enums, givens, extensions, unions, opaque types. */
enum Colour(val rgb: Int):
  case Red extends Colour(0xff0000)
  case Green extends Colour(0x00ff00)
  case Mixed(parts: List[Colour]) extends Colour(0)
  def hex: String = rgb.toHexString

trait Show[A]:
  def show(a: A): String
  extension (a: A) def shown: String = show(a)

object Show:
  given intShow: Show[Int] with
    def show(a: Int): String = a.toString
  given listShow[A](using inner: Show[A]): Show[List[A]] with
    def show(a: List[A]): String = a.map(inner.show).mkString

@deprecated("for the test", "1")
@SerialVersionUID(1L)
class Annotated:
  @inline
  final def marked: Int = 1

object Scala3Only:
  opaque type Token = String
  def token(s: String): Token = s
  def union(x: Int | String): String & Matchable = x.toString
  def using1[A](a: A)(using s: Show[A]): String = s.show(a)
  def context(f: Show[Int] ?=> Int): Int = 1
  inline def fast(inline x: Int): Int = x + 1
  extension [A](xs: List[A]) def second: Option[A] = xs.drop(1).headOption
  def poly(f: [T] => List[T] => Int): Int = f(List(1))
  type Elem[X] = X match { case String => Char; case Array[t] => t }
  def elem[X](x: X): Elem[X] = ???
  def bounded[A: Show](a: A): String = summon[Show[A]].show(a)

def topLevel(n: Int, by: Int = 2): Int = n * by
val topValue: String = "v"
