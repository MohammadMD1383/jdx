package dev.jdx.groovyfix

import groovy.transform.CompileStatic
import groovy.transform.TypeChecked
import groovy.transform.Immutable
import groovy.transform.TupleConstructor
import groovy.transform.Field

/** Properties, defaults, untyped code: the everyday Groovy class. */
class Person {
    String name
    int age = 3
    final String id = 'x'
    boolean active
    def anything
    static String kind = 'person'
    private String secret
    protected int guarded
    public int open
    List<String> tags = []

    def greet(who, int times = 1, String sep = ', ') { "hello $who" * times }
    String typed(String a) { a }
    void each(Closure<String> action) { action(name) }
    def adder(int n) { { int x -> x + n } }
    String getComputed() { 'c' }
    def plus(Person other) { this }
    def 'a quoted name'() { 1 }
}

/** A trait with state, abstract, concrete, private and static members. */
trait Flying {
    int altitude = 10
    private int hidden = 1
    abstract String callSign()
    String fly(int by = 1) { "up $by" }
    private String inner() { 'i' }
    static int count() { 2 }
}

class Bird implements Flying {
    String callSign() { 'b' }
}

@CompileStatic
class Fast {
    int total
    int sum(List<Integer> xs) { int r = 0; for (x in xs) r += x; r }
    Closure<Integer> twice() { return { int x -> x * 2 } }
}

@TypeChecked
class Checked { int one() { 1 } }

class Mixed {
    @CompileStatic int fast(int a) { a + 1 }
    def slow(a) { a + 1 }
}

@Immutable class Point { int x; int y }
@TupleConstructor class Pair { String left; String right }
enum Level { LOW, HIGH; int weight() { ordinal() } }
interface Plain { String go(String a) }
