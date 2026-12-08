package ru.ravel.ultracker

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class UltrackerApplication

fun main(args: Array<String>) {
    runApplication<ru.ravel.ultracker.UltrackerApplication>(*args)
}
