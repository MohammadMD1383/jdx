package dev.jdx.scalafix

import scala.annotation.tailrec
import scala.concurrent.Future
import scala.math.Ordering

/** A sealed family with a case class, a case object and a companion. */
sealed abstract class Shape(val label: String) {
  def area: Double
  def scale(by: Double): Shape
  protected def secret(): Int = 1
  private[scalafix] def packaged(n: Int): Int = n
  private[this] val hidden: Int = 3
  def reveal: Int = hidden
}

case class Circle(radius: Double, name: String = "circle") extends Shape(name) {
  def area: Double = math.Pi * radius * radius
  override def scale(by: Double): Circle = copy(radius = radius * by)
}

case object Unit1 extends Shape("unit") {
  def area: Double = 1.0
  def scale(by: Double): Shape = this
}

object Shape {
  val Default: Shape = Circle(1.0)
  var counter: Int = 0
  lazy val origin: (Int, Int) = (0, 0)
  implicit val byArea: Ordering[Shape] = Ordering.by[Shape, Double](_.area)
  def apply(radius: Double): Shape = Circle(radius)
  def largest[A <: Shape](first: A, rest: A*)(implicit ord: Ordering[A]): A =
    rest.foldLeft(first)((a, b) => ord.max(a, b))

  /** A type that lives only inside an object. */
  final class Builder(var size: Int) {
    def withSize(size: Int = 10): Builder = { this.size = size; this }
  }
  object Nested { def deep(x: Long): Long = x }
}

/** A trait with abstract, concrete, generic, by-name and symbolic members. */
trait Repo[F[_], +A, -K] {
  type Id
  def find(key: K): Option[A]
  def orElse[B >: A](key: K, default: => B): F[B]
  def each(f: A => Unit): Unit
  def both(f: (Int, String) => Boolean): Map[String, List[Int]] = Map.empty
  def +(n: Int): Int = n + 1
  def ::[B](b: B): List[B] = List(b)
  def idOf(key: K): Id
  val size: Int
  var limit: Int = 10
}

/** Overloads that differ only in what erasure keeps, defaults and curried lists. */
class Overloads(prefix: String) {
  def put(x: Int): String = prefix + x
  def put(x: String): String = prefix + x
  def put(x: List[Int]): String = prefix + x
  def put(x: AnyRef, y: Int): String = prefix + x + y
  def put(x: Array[Int]): String = prefix + x.length
  def withDefaults(a: Int, b: String = "b", c: Option[Int] = None): Int = a
  def curried(a: Int)(b: Int)(c: => Int): Int = a + b + c
  def tuple(t: (Int, String)): (String, Int) = (t._2, t._1)
  def nothing: Nothing = throw new RuntimeException("x")
  def future(n: Long): Future[Seq[String]] = Future.successful(Seq.empty)
  def arrays[T](a: Array[T], b: Array[Array[Byte]]): Array[T] = a
  def structural(x: AnyRef { def close(): Unit }): Unit = ()
  def single(x: Shape.type): Shape.type = x
  def wild(x: Class[_ <: Shape], y: List[_]): Unit = ()
  def `a name`(x: Int): Int = x
  @tailrec final def loop(n: Int): Int = if (n <= 0) 0 else loop(n - 1)
  class Inner(val depth: Int) { def outer: Overloads = Overloads.this }
  def inner(d: Int): Inner = new Inner(d)
}

/** A value class: its methods compile to static `$extension` methods. */
class Meters(val value: Double) extends AnyVal {
  def plus(other: Meters): Meters = new Meters(value + other.value)
}

/** A class whose own name is symbolic: `$bar$greater` in the class file. */
class |>(val left: Shape) {
  def run(): Double = left.area + Shape.Default.area
}

/** Holds an anonymous class, whose name (`Anonymous$$anon$1`) the model cannot represent. */
object Anonymous {
  def job(shape: Shape): Runnable = new Runnable {
    def run(): Unit = { new |>(shape).run(); () }
  }
}

/** A plain object: `Util.class` holds only static forwarders. */
object Util {
  final val Limit = 42
  def join(parts: Seq[String], sep: String = ","): String = parts.mkString(sep)
  def meters(m: Meters): Meters = m
}
