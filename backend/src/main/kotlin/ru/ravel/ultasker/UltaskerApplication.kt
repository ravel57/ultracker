package ru.ravel.ultasker

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class UltaskerApplication

fun main(args: Array<String>) {
    runApplication<ru.ravel.ultasker.UltaskerApplication>(*args)
}
